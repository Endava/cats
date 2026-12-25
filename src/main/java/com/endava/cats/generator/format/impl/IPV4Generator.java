package com.endava.cats.generator.format.impl;

import com.endava.cats.generator.format.api.InvalidDataFormatGenerator;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.generator.format.api.PropertySanitizer;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.WordUtils;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A generator class implementing interfaces for generating valid and invalid IPv4 address data formats.
 * It also implements the OpenAPIFormat interface.
 */
@Singleton
public class IPV4Generator implements ValidDataFormatGenerator, InvalidDataFormatGenerator, OpenAPIFormat {
    private static final Set<String> EXCLUDED_FORMATS = Set.of("cidr", "ipv4cidr", "ipv6cidr", "ipv6", "iprange");
    private static final Set<String> IP_NAME_WORDS = Set.of("ip", "ipaddress");
    private static final Pattern LOWERCASE_IP_NAME = Pattern.compile(
            "(client|source|src|destination|dest|remote|local|public|private|external|internal|server|host|node|lan|wan)ip(address)?");

    @Override
    public Object generate(Schema<?> schema) {
        return IntStream.range(0, 4)
                .mapToObj(i -> String.valueOf(CatsRandom.instance().nextInt(254) + 1))
                .collect(Collectors.joining("."));
    }

    @Override
    public boolean appliesTo(String format, String propertyName) {
        if ("ip".equalsIgnoreCase(format) || "ipv4".equalsIgnoreCase(format)) {
            return true;
        }
        if (EXCLUDED_FORMATS.contains(PropertySanitizer.sanitize(format))) {
            return false;
        }
        return isIpAddressName(propertyName);
    }

    /**
     * Checks whether the last segment of a property path names an IP address, matching {@code ip} only as a whole word,
     * such as {@code ip}, {@code sourceIp}, {@code floating_ip}, {@code ipAddress} or {@code privateIpAddress}.
     * Names without word boundaries, such as {@code clientip}, only match for well-known prefixes.
     *
     * @param propertyName the property name or {@code #}-separated property path
     * @return true if the property names an IP address
     */
    public static boolean isIpAddressName(String propertyName) {
        String lastSegment = propertyName.substring(propertyName.lastIndexOf('#') + 1);
        List<String> words = WordUtils.splitWords(lastSegment).stream().map(word -> word.toLowerCase(Locale.ROOT)).toList();
        if (words.isEmpty()) {
            return false;
        }
        String lastWord = words.getLast();
        String lastTwoWords = words.size() > 1 ? words.get(words.size() - 2) + lastWord : lastWord;
        return IP_NAME_WORDS.contains(lastWord) || IP_NAME_WORDS.contains(lastTwoWords) || LOWERCASE_IP_NAME.matcher(lastWord).matches();
    }

    @Override
    public String getAlmostValidValue() {
        return "10.10.10.300";
    }

    @Override
    public String getTotallyWrongValue() {
        return "255.";
    }

    @Override
    public List<String> matchingFormats() {
        return List.of("ip", "ipv4");
    }
}
