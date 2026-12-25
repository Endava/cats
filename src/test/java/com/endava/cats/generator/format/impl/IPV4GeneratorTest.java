package com.endava.cats.generator.format.impl;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class IPV4GeneratorTest {

    private IPV4Generator ipv4Generator;

    @BeforeEach
    void setup() {
        ipv4Generator = new IPV4Generator();
    }

    @ParameterizedTest
    @CsvSource({"not,ip,true", "not,ipaddress,true", "not,hostIp,true", "not,zip,false", "ip,something,true", "ipv4,something,true", "not,something,false", "not,citizenship,false",
            "not,ipAddress,true", "not,IP,true", "not,remoteIPAddress,true", "not,floating_ip,true", "not,server#ip_address,true", "not,privateIpAddress,true",
            "not,sip_address,false", "not,DigestTipAddress,false", "not,membership,false", "not,tip,false", "not,flip,false", "not,quickship,false",
            "not,'',false", "ipv6,ip,false", "not,clientip,true", "not,publicip,true", "not,server#sourceip,true", "not,lanip,true",
            "not,clientipaddress,true", "not,last_remoteip,true", "not,vip,false", "not,ownership,false", "not,shipaddress,false", "not,internship,false"})
    void shouldRecognizeIpAddress(String format, String property, boolean expected) {
        boolean isIp = ipv4Generator.appliesTo(format, property);
        Assertions.assertThat(isIp).isEqualTo(expected);
    }

    @Test
    void shouldGenerate() {
        Assertions.assertThat(ipv4Generator.generate(new Schema<>()).toString()).matches("[0-9]+.[0-9]+.[0-9]+.[0-9]+");
    }

    @Test
    void givenAIPV4FormatGeneratorStrategy_whenGettingTheAlmostValidValue_thenTheValueIsReturnedAsExpected() {
        Assertions.assertThat(ipv4Generator.getAlmostValidValue()).isEqualTo("10.10.10.300");
    }

    @Test
    void givenAIPV4FormatGeneratorStrategy_whenGettingTheTotallyWrongValue_thenTheValueIsReturnedAsExpected() {
        Assertions.assertThat(ipv4Generator.getTotallyWrongValue()).isEqualTo("255.");
    }
}
