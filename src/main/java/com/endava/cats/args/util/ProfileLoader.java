package com.endava.cats.args.util;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.google.gson.annotations.SerializedName;
import jakarta.inject.Singleton;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedSet;
import java.util.Set;
import java.util.TreeSet;

@Singleton
public class ProfileLoader {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ProfileLoader.class);
    private static final String BUILT_IN_PROFILES = "fuzzer-profiles.yml";

    private Map<String, Profile> builtInProfiles;
    private Map<String, Profile> profiles;

    public ProfileLoader() {
        loadBuiltInProfiles();
    }

    private void loadBuiltInProfiles() {
        profiles = new HashMap<>();
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BUILT_IN_PROFILES)) {
            if (is == null) {
                throw new IllegalStateException("Built-in profiles resource not found: " + BUILT_IN_PROFILES);
            }
            Map<String, Profile> parsed = parseYamlStream(is, BUILT_IN_PROFILES);
            mergeAndResolveProfiles(parsed);
            builtInProfiles = Map.copyOf(profiles);
            logger.debug("Loaded {} built-in profiles", profiles.size());
        } catch (Exception e) {
            logger.error("Failed to load built-in profiles", e);
            builtInProfiles = Map.of();
            profiles = new HashMap<>();
        }
    }

    public void resetToBuiltInProfiles() {
        profiles = new HashMap<>(builtInProfiles);
    }

    public void loadProfiles(Map<String, Profile> customProfiles) {
        if (customProfiles == null || customProfiles.isEmpty()) {
            return;
        }
        Map<String, Profile> sanitized = new LinkedHashMap<>();
        customProfiles.forEach((name, profile) -> {
            if (name != null && profile != null) {
                List<String> validatedExtends = profile.extendsProfiles().stream()
                        .map(parent -> requireNonBlankParent(name, parent))
                        .toList();
                sanitized.put(name, new Profile(name, profile.description(), profile.fuzzers(), validatedExtends));
            }
        });
        mergeAndResolveProfiles(sanitized);
        logger.debug("Loaded {} custom profiles from configuration", sanitized.size());
    }

    public void loadCustomProfiles(Path customProfileFile) {
        try (InputStream is = Files.newInputStream(customProfileFile)) {
            Map<String, Profile> parsed = parseYamlStream(is, String.valueOf(customProfileFile));
            mergeAndResolveProfiles(parsed);
            logger.debug("Loaded custom profiles from: {}", customProfileFile);
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Failed to read custom profiles from '%s': %s".formatted(customProfileFile, e.getMessage()), e);
        } catch (RuntimeException e) {
            if (e instanceof IllegalArgumentException) {
                throw e;
            }
            throw new IllegalArgumentException(
                    "Failed to parse custom profiles from '%s': %s".formatted(customProfileFile, e.getMessage()), e);
        }
    }

    private Map<String, Profile> parseYamlStream(InputStream is, String sourceName) {
        Object loaded = new Yaml().load(is);
        if (!(loaded instanceof Map<?, ?> root) || !(root.get("profiles") instanceof Map<?, ?> profilesData)) {
            throw new IllegalArgumentException(
                    "Invalid profiles file '%s': missing top-level 'profiles' mapping".formatted(sourceName));
        }
        Map<String, Profile> parsed = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : profilesData.entrySet()) {
            String profileName = String.valueOf(entry.getKey());
            parsed.put(profileName, parseProfileEntry(profileName, entry.getValue()));
        }
        return parsed;
    }

    private Profile parseProfileEntry(String profileName, Object rawValue) {
        if (!(rawValue instanceof Map<?, ?> profileData)) {
            throw new IllegalArgumentException(
                    "Invalid profile definition for '%s': expected a YAML mapping".formatted(profileName));
        }
        Object rawDescription = profileData.get("description");
        if (rawDescription != null && !(rawDescription instanceof String)) {
            throw new IllegalArgumentException(
                    "Invalid 'description' in profile '%s': expected a string".formatted(profileName));
        }
        String description = rawDescription == null ? "" : (String) rawDescription;
        List<String> fuzzers = parseFuzzers(profileName, profileData.get("fuzzers"));
        List<String> extendsProfiles = parseExtends(profileName, profileData.get("extends"));
        return new Profile(profileName, description, fuzzers, extendsProfiles);
    }

    private List<String> parseFuzzers(String profileName, Object rawFuzzers) {
        if (rawFuzzers == null) {
            return List.of();
        }
        if (!(rawFuzzers instanceof List<?> rawList)) {
            throw new IllegalArgumentException(
                    "Invalid 'fuzzers' in profile '%s': expected a list of fuzzer names".formatted(profileName));
        }
        List<String> result = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            if (!(item instanceof String text) || text.isBlank()) {
                throw new IllegalArgumentException(
                        "Invalid fuzzer entry in profile '%s': entries must be non-blank strings".formatted(profileName));
            }
            result.add(text.trim());
        }
        return List.copyOf(result);
    }

    private List<String> parseExtends(String profileName, Object rawExtends) {
        if (rawExtends == null) {
            return List.of();
        }
        if (rawExtends instanceof String singleParent) {
            return List.of(requireNonBlankParent(profileName, singleParent));
        }
        if (rawExtends instanceof List<?> parentList) {
            if (parentList.isEmpty()) {
                throw new IllegalArgumentException(
                        "Invalid 'extends' in profile '%s': list must not be empty".formatted(profileName));
            }
            List<String> parents = new ArrayList<>(parentList.size());
            for (Object item : parentList) {
                if (!(item instanceof String text)) {
                    throw new IllegalArgumentException(
                            "Invalid 'extends' entry in profile '%s': entries must be profile name strings".formatted(profileName));
                }
                parents.add(requireNonBlankParent(profileName, text));
            }
            return List.copyOf(parents);
        }
        throw new IllegalArgumentException(
                "Invalid 'extends' in profile '%s': expected a profile name or list of profile names".formatted(profileName));
    }

    private String requireNonBlankParent(String profileName, String parentName) {
        if (parentName.isBlank()) {
            throw new IllegalArgumentException(
                    "Invalid 'extends' in profile '%s': parent profile name must not be blank".formatted(profileName));
        }
        return parentName.trim();
    }

    private void mergeAndResolveProfiles(Map<String, Profile> incoming) {
        if (incoming.isEmpty()) {
            return;
        }
        Map<String, Profile> baseSnapshot = Map.copyOf(profiles);
        ResolutionContext ctx = new ResolutionContext(
                incoming, baseSnapshot, new LinkedHashMap<>(), new LinkedHashSet<>());
        for (String profileName : incoming.keySet()) {
            resolveProfile(profileName, profileName, ctx);
        }
        ctx.resolved().forEach((name, resolvedProfile) -> {
            if (profiles.containsKey(name)) {
                logger.info("Overriding existing profile: {}", name);
            }
            profiles.put(name, resolvedProfile);
        });
    }

    private Profile resolveProfile(String name, String requestedBy, ResolutionContext ctx) {
        Profile cached = ctx.resolved().get(name);
        if (cached != null) {
            return cached;
        }
        if (ctx.visiting().contains(name)) {
            throw new IllegalArgumentException("Cyclic profile inheritance detected: " + formatCycle(ctx.visiting(), name));
        }
        Profile raw = ctx.incoming().get(name);
        if (raw == null) {
            return resolveFromBase(name, requestedBy, ctx);
        }
        if (raw.extendsProfiles().isEmpty()) {
            ctx.resolved().put(name, raw);
            return raw;
        }
        Profile resolved = resolveWithParents(raw, ctx);
        ctx.resolved().put(name, resolved);
        return resolved;
    }

    private Profile resolveFromBase(String name, String requestedBy, ResolutionContext ctx) {
        Profile baseProfile = ctx.base().get(name);
        if (baseProfile != null) {
            return baseProfile;
        }
        Set<String> available = new TreeSet<>(ctx.base().keySet());
        available.addAll(ctx.incoming().keySet());
        throw new IllegalArgumentException(
                "Profile '%s' extends unknown profile '%s'. Available profiles: %s".formatted(requestedBy, name, available));
    }

    private Profile resolveWithParents(Profile raw, ResolutionContext ctx) {
        ctx.visiting().add(raw.name());
        try {
            List<Profile> parents = raw.extendsProfiles().stream()
                    .map(parentName -> resolveParent(raw.name(), parentName, ctx))
                    .toList();
            List<String> mergedFuzzers = mergeParentFuzzers(raw, parents);
            return new Profile(raw.name(), raw.description(), mergedFuzzers, raw.extendsProfiles());
        } finally {
            ctx.visiting().remove(raw.name());
        }
    }

    private Profile resolveParent(String childName, String parentName, ResolutionContext ctx) {
        if (parentName.equals(childName)) {
            Profile prior = ctx.base().get(childName);
            if (prior != null) {
                return prior;
            }
            throw new IllegalArgumentException(
                    "Cyclic profile inheritance detected: %s -> %s".formatted(childName, childName));
        }
        return resolveProfile(parentName, childName, ctx);
    }

    private List<String> mergeParentFuzzers(Profile child, List<Profile> parents) {
        boolean inheritsAllFuzzers = parents.stream().anyMatch(parent -> parent.fuzzers().isEmpty());
        if (inheritsAllFuzzers) {
            if (!child.fuzzers().isEmpty()) {
                logger.info("Profile '{}' extends a profile that enables all fuzzers; keeping all fuzzers enabled", child.name());
            }
            return List.of();
        }
        Set<String> merged = new LinkedHashSet<>();
        parents.forEach(parent -> merged.addAll(parent.fuzzers()));
        merged.addAll(child.fuzzers());
        return List.copyOf(merged);
    }

    private static String formatCycle(SequencedSet<String> visiting, String repeated) {
        List<String> ordered = List.copyOf(visiting);
        int startIndex = ordered.indexOf(repeated);
        List<String> cycle = new ArrayList<>(ordered.subList(Math.max(startIndex, 0), ordered.size()));
        cycle.add(repeated);
        return String.join(" -> ", cycle);
    }

    public Optional<Profile> getProfile(String profileName) {
        return Optional.ofNullable(profiles.get(profileName));
    }

    public Set<String> getAvailableProfiles() {
        return profiles.keySet();
    }

    public Collection<Profile> getAvailableProfilesDetails() {
        return profiles.values();
    }

    private record ResolutionContext(
            Map<String, Profile> incoming,
            Map<String, Profile> base,
            Map<String, Profile> resolved,
            SequencedSet<String> visiting) {
    }

    public record Profile(
            String name,
            String description,
            List<String> fuzzers,
            @SerializedName("extends") List<String> extendsProfiles) {

        public Profile {
            description = description == null ? "" : description;
            fuzzers = fuzzers == null ? List.of() : List.copyOf(fuzzers);
            extendsProfiles = extendsProfiles == null ? List.of() : List.copyOf(extendsProfiles);
        }

        public Profile(String name, String description, List<String> fuzzers) {
            this(name, description, fuzzers, List.of());
        }

        public String displayDescription() {
            if (extendsProfiles.isEmpty()) {
                return description;
            }
            String extendsLabel = "extends: " + String.join(", ", extendsProfiles);
            return description.isBlank() ? extendsLabel : "%s (%s)".formatted(description, extendsLabel);
        }
    }
}