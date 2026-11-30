package com.endava.cats.args.util;

import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import jakarta.inject.Singleton;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Singleton
public class ProfileLoader {
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(ProfileLoader.class);
    private static final String BUILT_IN_PROFILES = "fuzzer-profiles.yml";

    private Map<String, Profile> builtInProfiles;
    private Map<String, Profile> profiles;

    public ProfileLoader() {
        loadBuiltInProfiles();
    }

    @SuppressWarnings("unchecked")
    private void loadBuiltInProfiles() {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BUILT_IN_PROFILES)) {

            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(is);
            Map<String, Object> profilesData = (Map<String, Object>) data.get("profiles");

            Map<String, Profile> loaded = new HashMap<>();
            for (Map.Entry<String, Object> entry : profilesData.entrySet()) {
                String profileName = entry.getKey();
                Map<String, Object> profileData = (Map<String, Object>) entry.getValue();

                Profile profile = new Profile(
                        profileName,
                        (String) profileData.get("description"),
                        (List<String>) profileData.getOrDefault("fuzzers", Collections.emptyList())
                );
                loaded.put(profileName, profile);
            }

            builtInProfiles = Map.copyOf(loaded);
            profiles = new HashMap<>(builtInProfiles);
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
        customProfiles.forEach((profileName, profile) -> {
            if (profiles.containsKey(profileName)) {
                logger.info("Overriding built-in profile: {}", profileName);
            }
            profiles.put(profileName, profile);
        });
        logger.debug("Loaded {} custom profiles from configuration", customProfiles.size());
    }

    @SuppressWarnings("unchecked")
    public void loadCustomProfiles(Path customProfileFile) {
        try {
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(Files.newInputStream(customProfileFile));
            Map<String, Object> profilesData = (Map<String, Object>) data.get("profiles");

            for (Map.Entry<String, Object> entry : profilesData.entrySet()) {
                String profileName = entry.getKey();
                Map<String, Object> profileData = (Map<String, Object>) entry.getValue();

                Profile profile = new Profile(
                        profileName,
                        (String) profileData.get("description"),
                        (List<String>) profileData.getOrDefault("fuzzers", Collections.emptyList())
                );

                if (profiles.containsKey(profileName)) {
                    logger.info("Overriding built-in profile: {}", profileName);
                }
                profiles.put(profileName, profile);
            }

            logger.debug("Loaded custom profiles from: {}", customProfileFile);
        } catch (Exception e) {
            logger.error("Failed to load custom profiles from: {}", customProfileFile, e);
        }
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

    public record Profile(String name, String description, List<String> fuzzers) {
    }
}