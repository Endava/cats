package com.endava.cats.args.util;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@QuarkusTest
@DisplayName("ProfileLoader Tests")
class ProfileLoaderTest {

    ProfileLoader profileLoader;

    @BeforeEach
    void setUp() {
        // Create a fresh ProfileLoader instance for each test to avoid state pollution
        profileLoader = new ProfileLoader();
    }

    @ParameterizedTest
    @ValueSource(strings = {"security", "ci", "crash"})
    void shouldIncludeBase64DecoderBoundaryChecks(String profile) {
        Assertions.assertThat(profileLoader.getProfile(profile).orElseThrow().fuzzers()).containsOnlyOnce(
                "Base64DecoderBoundaryFields", "EncodedAuthenticationHeaders", "JsonNestingDepth", "NumericParserBoundaryFields",
                "RegexEngineAndPatternDifferentialFields", "UnicodeNormalizationDifferentialFields",
                "ContentTypeParameterDifferentialHeaders", "CombinatorialBoundaryAndHeaderHavoc");
    }

    @Test
    void shouldIncludeAccessPolicyOraclesInSecurityComplianceAndCiOnly() {
        Assertions.assertThat(profileLoader.getProfile("security").orElseThrow().fuzzers())
                .contains("AuthenticatedRejectedAsAnonymous", "ResourceExistenceLeakage", "AnonymousAccessWhereDenied");
        Assertions.assertThat(profileLoader.getProfile("compliance").orElseThrow().fuzzers())
                .contains("AuthenticatedRejectedAsAnonymous", "ResourceExistenceLeakage", "AnonymousAccessWhereDenied");
        Assertions.assertThat(profileLoader.getProfile("ci").orElseThrow().fuzzers())
                .contains("AuthenticatedRejectedAsAnonymous");
        Assertions.assertThat(profileLoader.getProfile("crash").orElseThrow().fuzzers())
                .doesNotContain("AuthenticatedRejectedAsAnonymous", "ResourceExistenceLeakage", "AnonymousAccessWhereDenied");
        Assertions.assertThat(profileLoader.getProfile("coverage").orElseThrow().fuzzers())
                .doesNotContain("AuthenticatedRejectedAsAnonymous", "ResourceExistenceLeakage", "AnonymousAccessWhereDenied");
    }

    @Test
    void shouldAppendDecoderAndParserChecksAfterExistingCrashFuzzers() {
        Assertions.assertThat(profileLoader.getProfile("crash").orElseThrow().fuzzers()).endsWith(
                "Base64DecoderBoundaryFields", "EncodedAuthenticationHeaders", "JsonNestingDepth", "NumericParserBoundaryFields",
                "RegexEngineAndPatternDifferentialFields", "UnicodeNormalizationDifferentialFields",
                "ContentTypeParameterDifferentialHeaders", "CombinatorialBoundaryAndHeaderHavoc");
    }

    @Nested
    @DisplayName("Health-Check Profile Tests")
    class HealthCheckProfileTests {
        @Test
        @DisplayName("Should load health-check profile")
        void shouldLoadHealthCheckProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("health-check");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("health-check");
            Assertions.assertThat(profile.get().description())
                    .contains("health check")
                    .containsIgnoringCase("reachable");
            Assertions.assertThat(profile.get().fuzzers())
                    .containsExactly("HappyPath")
                    .hasSize(1);
        }

        @Test
        @DisplayName("Should have minimal fuzzers for quick API verification")
        void shouldHaveMinimalFuzzersForHealthCheck() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("health-check");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().fuzzers())
                    .hasSize(1)
                    .contains("HappyPath");
        }
    }

    @Nested
    @DisplayName("Built-in Profiles")
    class BuiltInProfilesTests {

        @Test
        @DisplayName("Should load all built-in profiles")
        void shouldLoadBuiltInProfiles() {
            Set<String> availableProfiles = profileLoader.getAvailableProfiles();

            Assertions.assertThat(availableProfiles)
                    .containsExactlyInAnyOrder("type-coercion", "security", "quick", "compliance", "ci", "coverage", "crash", "full", "health-check");
        }

        @Test
        @DisplayName("Should load type-coercion, coverage, and crash profiles with valid fuzzer names")
        void shouldLoadTypeCoercionCoverageAndCrashProfiles() {
            Optional<ProfileLoader.Profile> typeCoercion = profileLoader.getProfile("type-coercion");
            Optional<ProfileLoader.Profile> coverage = profileLoader.getProfile("coverage");
            Optional<ProfileLoader.Profile> crash = profileLoader.getProfile("crash");

            Assertions.assertThat(typeCoercion).isPresent();
            Assertions.assertThat(typeCoercion.get().fuzzers())
                    .contains("HappyPath", "NumericValuesInStringFields", "EpochNumberInDateTimeFields")
                    .allMatch(name -> !name.startsWith("Coercion"));
            Assertions.assertThat(coverage).isPresent();
            Assertions.assertThat(coverage.get().fuzzers())
                    .contains("HappyPath", "OnlyRequiredFields", "RemoveFields", "NumericValuesInStringFields");
            Assertions.assertThat(crash).isPresent();
            Assertions.assertThat(crash.get().fuzzers())
                    .contains("HappyPath", "ExtremeNegativeNumbersInIntegerFields", "SqlInjectionInStringFields", "SortColumnOrmLeakFields");
        }

        @Test
        @DisplayName("Should load security profile with correct fuzzers")
        void shouldLoadSecurityProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("security");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("security");
            Assertions.assertThat(profile.get().description()).contains("Security-focused");
            Assertions.assertThat(profile.get().fuzzers())
                    .contains(
                            "SqlInjectionInStringFields",
                            "NoSqlInjectionInStringFields",
                            "XssInjectionInStringFields",
                            "BypassAuthentication",
                            "MassAssignment",
                            "SortColumnOrmLeakFields",
                            "IdempotencyKeyConflict"
                    );
        }

        @Test
        @DisplayName("Should load quick profile with correct fuzzers")
        void shouldLoadQuickProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("quick");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("quick");
            Assertions.assertThat(profile.get().description()).contains("Fast app-focused smoke suite");
            Assertions.assertThat(profile.get().fuzzers())
                    .contains(
                            "HappyPath",
                            "OnlyRequiredFields",
                            "RemoveFields",
                            "NullValuesInFields",
                            "NullElementsInArrayFields",
                            "AllFieldsAtMaxBoundary",
                            "PatchOmittedFieldsClobber",
                            "CheckDeletedResourcesNotAvailable"
                    )
                    .doesNotContain(
                            "UnsupportedContentTypesHeaders",
                            "SqlInjectionInStringFields",
                            "MassAssignment",
                            "NumericValuesInStringFields"
                    );
        }

        @Test
        @DisplayName("Should load compliance profile with correct fuzzers")
        void shouldLoadComplianceProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("compliance");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("compliance");
            Assertions.assertThat(profile.get().description()).contains("OWASP");
            Assertions.assertThat(profile.get().fuzzers())
                    .contains(
                            "InsecureDirectObjectReferences",
                            "MassAssignment",
                            "SSRFInUrlFields"
                    );
        }

        @Test
        @DisplayName("Should load ci profile with correct fuzzers")
        void shouldLoadCiProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("ci");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("ci");
            Assertions.assertThat(profile.get().description()).contains("CI/CD");
            Assertions.assertThat(profile.get().fuzzers())
                    .contains(
                            "HappyPath",
                            "OnlyRequiredFields",
                            "MinGreaterThanMaxFields",
                            "DateRangeInversion",
                            "SortColumnOrmLeakFields",
                            "IdempotencyKeyConflict"
                    );
        }

        @Test
        @DisplayName("Should load full profile with empty fuzzer list")
        void shouldLoadFullProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("full");

            Assertions.assertThat(profile).isPresent();
            Assertions.assertThat(profile.get().name()).isEqualTo("full");
            Assertions.assertThat(profile.get().description()).contains("Complete test suite");
            Assertions.assertThat(profile.get().fuzzers()).isEmpty();
        }

        @Test
        @DisplayName("Should return empty for non-existent profile")
        void shouldReturnEmptyForNonExistentProfile() {
            Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("non-existent");

            Assertions.assertThat(profile).isEmpty();
        }
    }

    @Nested
    @DisplayName("Custom Profiles")
    class CustomProfilesTests {

        @Test
        @DisplayName("Should load custom profile from file")
        void shouldLoadCustomProfile() throws IOException {
            // Given
            String customProfileContent = """
                    profiles:
                      custom-test:
                        description: "Custom test profile"
                        fuzzers:
                          - HappyPath
                          - SqlInjectionInStringFields
                    """;

            Path tempFile = Files.createTempFile("custom-profile", ".yml");
            Files.writeString(tempFile, customProfileContent);

            try {
                // When
                profileLoader.loadCustomProfiles(tempFile);
                Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("custom-test");

                // Then
                Assertions.assertThat(profile).isPresent();
                Assertions.assertThat(profile.get().name()).isEqualTo("custom-test");
                Assertions.assertThat(profile.get().description()).isEqualTo("Custom test profile");
                Assertions.assertThat(profile.get().fuzzers())
                        .containsExactly("HappyPath", "SqlInjectionInStringFields");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should override built-in profile with custom profile")
        void shouldOverrideBuiltInProfile() throws IOException {
            // Given
            String customProfileContent = """
                    profiles:
                      security:
                        description: "My custom security profile"
                        fuzzers:
                          - HappyPath
                    """;

            Path tempFile = Files.createTempFile("override-profile", ".yml");
            Files.writeString(tempFile, customProfileContent);

            try {
                // When
                profileLoader.loadCustomProfiles(tempFile);
                Optional<ProfileLoader.Profile> profile = profileLoader.getProfile("security");

                // Then
                Assertions.assertThat(profile).isPresent();
                Assertions.assertThat(profile.get().description()).isEqualTo("My custom security profile");
                Assertions.assertThat(profile.get().fuzzers()).containsExactly("HappyPath");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should load multiple custom profiles")
        void shouldLoadMultipleCustomProfiles() throws IOException {
            // Given
            String customProfileContent = """
                    profiles:
                      profile1:
                        description: "First profile"
                        fuzzers:
                          - HappyPath
                      profile2:
                        description: "Second profile"
                        fuzzers:
                          - RemoveFields
                    """;

            Path tempFile = Files.createTempFile("multi-profile", ".yml");
            Files.writeString(tempFile, customProfileContent);

            try {
                // When
                profileLoader.loadCustomProfiles(tempFile);

                // Then
                Assertions.assertThat(profileLoader.getAvailableProfiles())
                        .contains("profile1", "profile2");

                Optional<ProfileLoader.Profile> profile1 = profileLoader.getProfile("profile1");
                Optional<ProfileLoader.Profile> profile2 = profileLoader.getProfile("profile2");

                Assertions.assertThat(profile1).isPresent();
                Assertions.assertThat(profile2).isPresent();
                Assertions.assertThat(profile1.get().fuzzers()).containsExactly("HappyPath");
                Assertions.assertThat(profile2.get().fuzzers()).containsExactly("RemoveFields");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should load inline profile map and reset cleanly to built-in profiles")
        void shouldLoadProfileMapAndResetToBuiltIn() {
            profileLoader.loadProfiles(Map.of(
                    "team-ci", new ProfileLoader.Profile("team-ci", "Inline team profile", List.of("HappyPath"))));

            Assertions.assertThat(profileLoader.getProfile("team-ci")).isPresent();
            Assertions.assertThat(profileLoader.getProfile("team-ci").orElseThrow().fuzzers())
                    .containsExactly("HappyPath");

            profileLoader.resetToBuiltInProfiles();

            Assertions.assertThat(profileLoader.getProfile("team-ci")).isEmpty();
            Assertions.assertThat(profileLoader.getProfile("ci")).isPresent();
        }
    }

    @Nested
    @DisplayName("Profile Inheritance (extends)")
    class ProfileInheritanceTests {

        @Test
        @DisplayName("Should extend a single built-in profile and append deduplicated fuzzers")
        void shouldExtendSingleBuiltInProfile() throws IOException {
            Path tempFile = Files.createTempFile("extends-single", ".yml");
            Files.writeString(tempFile, """
                    profiles:
                      payment-health:
                        description: "Health check plus extra fuzzers"
                        extends: health-check
                        fuzzers:
                          - HappyPath
                          - RemoveFields
                          - MassAssignment
                    """);
            try {
                profileLoader.loadCustomProfiles(tempFile);
                ProfileLoader.Profile profile = profileLoader.getProfile("payment-health").orElseThrow();

                Assertions.assertThat(profile.extendsProfiles()).containsExactly("health-check");
                Assertions.assertThat(profile.fuzzers())
                        .containsExactly("HappyPath", "RemoveFields", "MassAssignment");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should extend multiple profiles and support multi-level forward-referenced chains")
        void shouldExtendMultipleAndChainedProfilesRegardlessOfDeclarationOrder() throws IOException {
            Path tempFile = Files.createTempFile("extends-multi-chain", ".yml");
            Files.writeString(tempFile, """
                    profiles:
                      leaf:
                        description: "Leaf combining mid and health-check"
                        extends:
                          - mid
                          - health-check
                        fuzzers:
                          - MassAssignment
                      mid:
                        description: "Mid extending base"
                        extends: base
                        fuzzers:
                          - RemoveFields
                      base:
                        fuzzers:
                          - OnlyRequiredFields
                    """);
            try {
                profileLoader.loadCustomProfiles(tempFile);
                ProfileLoader.Profile leaf = profileLoader.getProfile("leaf").orElseThrow();

                Assertions.assertThat(leaf.extendsProfiles()).containsExactly("mid", "health-check");
                Assertions.assertThat(leaf.fuzzers())
                        .containsExactly("OnlyRequiredFields", "RemoveFields", "HappyPath", "MassAssignment");
                Assertions.assertThat(profileLoader.getProfile("base").orElseThrow().description()).isEmpty();
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should allow overriding a built-in profile while extending its built-in definition")
        void shouldAllowSelfOverrideExtendingBuiltInProfile() throws IOException {
            Path tempFile = Files.createTempFile("extends-self-builtin", ".yml");
            Files.writeString(tempFile, """
                    profiles:
                      health-check:
                        description: "Extended health check"
                        extends: health-check
                        fuzzers:
                          - OnlyRequiredFields
                    """);
            try {
                profileLoader.loadCustomProfiles(tempFile);
                ProfileLoader.Profile profile = profileLoader.getProfile("health-check").orElseThrow();

                Assertions.assertThat(profile.description()).isEqualTo("Extended health check");
                Assertions.assertThat(profile.fuzzers()).containsExactly("HappyPath", "OnlyRequiredFields");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should keep all fuzzers enabled when extending full profile")
        void shouldPreserveAllFuzzersSemanticsWhenExtendingFullProfile() throws IOException {
            Path tempFile = Files.createTempFile("extends-full", ".yml");
            Files.writeString(tempFile, """
                    profiles:
                      custom-full:
                        description: "Extends full"
                        extends: full
                        fuzzers:
                          - RemoveFields
                    """);
            try {
                profileLoader.loadCustomProfiles(tempFile);
                ProfileLoader.Profile profile = profileLoader.getProfile("custom-full").orElseThrow();

                Assertions.assertThat(profile.fuzzers()).isEmpty();
                Assertions.assertThat(profile.extendsProfiles()).containsExactly("full");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should reject unknown parent profile without mutating loaded profiles")
        void shouldRejectUnknownParentAtomically() throws IOException {
            Path tempFile = Files.createTempFile("extends-unknown", ".yml");
            Files.writeString(tempFile, """
                    profiles:
                      valid-one:
                        fuzzers:
                          - HappyPath
                      broken-one:
                        extends: does-not-exist
                        fuzzers:
                          - RemoveFields
                    """);
            try {
                Assertions.assertThatThrownBy(() -> profileLoader.loadCustomProfiles(tempFile))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("broken-one")
                        .hasMessageContaining("does-not-exist");
                Assertions.assertThat(profileLoader.getProfile("valid-one")).isEmpty();
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {
                """
                profiles:
                  self-loop:
                    extends: self-loop
                    fuzzers:
                      - HappyPath
                """,
                """
                profiles:
                  alpha:
                    extends: beta
                  beta:
                    extends: alpha
                """,
                """
                profiles:
                  p1:
                    extends: p2
                  p2:
                    extends: p3
                  p3:
                    extends: p1
                """
        })
        @DisplayName("Should detect cyclic profile inheritance")
        void shouldDetectCyclicInheritance(String yamlContent) throws IOException {
            Path tempFile = Files.createTempFile("extends-cycle", ".yml");
            Files.writeString(tempFile, yamlContent);
            try {
                Assertions.assertThatThrownBy(() -> profileLoader.loadCustomProfiles(tempFile))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Cyclic profile inheritance detected");
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @ParameterizedTest
        @ValueSource(strings = {
                """
                profiles:
                  bad:
                    extends: ""
                """,
                """
                profiles:
                  bad:
                    extends: []
                """,
                """
                profiles:
                  bad:
                    extends: 42
                """,
                """
                notProfiles: {}
                """
        })
        @DisplayName("Should reject malformed extends or missing profiles root")
        void shouldRejectMalformedProfileFile(String yamlContent) throws IOException {
            Path tempFile = Files.createTempFile("extends-invalid", ".yml");
            Files.writeString(tempFile, yamlContent);
            try {
                Assertions.assertThatThrownBy(() -> profileLoader.loadCustomProfiles(tempFile))
                        .isInstanceOf(IllegalArgumentException.class);
            } finally {
                Files.deleteIfExists(tempFile);
            }
        }

        @Test
        @DisplayName("Should resolve extends when loading inline profile map from config")
        void shouldResolveExtendsFromInlineProfileMap() {
            profileLoader.loadProfiles(Map.of(
                    "team-health", new ProfileLoader.Profile(
                            "team-health", "Team health check", List.of("RemoveFields"), List.of("health-check"))));

            ProfileLoader.Profile resolved = profileLoader.getProfile("team-health").orElseThrow();
            Assertions.assertThat(resolved.fuzzers()).containsExactly("HappyPath", "RemoveFields");
            Assertions.assertThat(resolved.extendsProfiles()).containsExactly("health-check");
            Assertions.assertThat(resolved.displayDescription()).isEqualTo("Team health check (extends: health-check)");
            Assertions.assertThat(new ProfileLoader.Profile("p", "", List.of(), List.of("ci")).displayDescription())
                    .isEqualTo("extends: ci");
        }

        @Test
        @DisplayName("Should normalize map key name and reject blank extends entries in loadProfiles")
        void shouldNormalizeKeyNameAndRejectBlankExtendsInLoadProfiles() {
            Map<String, ProfileLoader.Profile> cyclicProfiles = Map.of(
                    "cyclic-key", new ProfileLoader.Profile("different-name", "", List.of(), List.of("cyclic-key")));
            Assertions.assertThatThrownBy(() -> profileLoader.loadProfiles(cyclicProfiles))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Cyclic profile inheritance detected");

            Map<String, ProfileLoader.Profile> blankParentProfiles = Map.of(
                    "blank-parent", new ProfileLoader.Profile("blank-parent", "", List.of(), List.of("   ")));
            Assertions.assertThatThrownBy(() -> profileLoader.loadProfiles(blankParentProfiles))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("must not be blank");
        }

        @Test
        @DisplayName("Should ignore null/empty inline maps and null profile entries")
        void shouldIgnoreNullEmptyAndNullEntriesInLoadProfiles() {
            int beforeCount = profileLoader.getAvailableProfilesDetails().size();
            profileLoader.loadProfiles(null);
            profileLoader.loadProfiles(Map.of());
            Map<String, ProfileLoader.Profile> mapWithNull = new HashMap<>();
            mapWithNull.put("ignored", null);
            mapWithNull.put(null, new ProfileLoader.Profile("x", null, null, null));
            profileLoader.loadProfiles(mapWithNull);

            Assertions.assertThat(profileLoader.getAvailableProfilesDetails()).hasSize(beforeCount);
        }

        @Test
        @DisplayName("Should report readable errors for missing file, malformed YAML, and invalid YAML field types")
        void shouldRejectMissingFileMalformedYamlAndInvalidFieldTypes() throws IOException {
            Path missing = Path.of("/non-existent-cats-profiles-" + System.nanoTime() + ".yml");
            Assertions.assertThatThrownBy(() -> profileLoader.loadCustomProfiles(missing))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Failed to read custom profiles");

            List<String> invalidYamls = List.of(
                    "profiles: [:::\n",
                    "profiles:\n  bad-entry: just-a-string\n",
                    "profiles:\n  bad-desc:\n    description: 42\n",
                    "profiles:\n  bad-fuzzers:\n    fuzzers: not-a-list\n",
                    "profiles:\n  blank-fuzzer:\n    fuzzers:\n      - \"   \"\n",
                    "profiles:\n  numeric-fuzzer:\n    fuzzers:\n      - 123\n",
                    "profiles:\n  numeric-extends:\n    extends:\n      - 99\n"
            );
            for (String yaml : invalidYamls) {
                Path tempFile = Files.createTempFile("invalid-profile-types-", ".yml");
                try {
                    Files.writeString(tempFile, yaml);
                    Assertions.assertThatThrownBy(() -> profileLoader.loadCustomProfiles(tempFile))
                            .isInstanceOf(IllegalArgumentException.class);
                } finally {
                    Files.deleteIfExists(tempFile);
                }
            }
        }

        @Test
        @DisplayName("Should handle empty profiles map in YAML file and Profile record defaults")
        void shouldHandleEmptyProfilesYamlAndRecordDefaults() throws IOException {
            Path tempFile = Files.createTempFile("empty-profiles-", ".yml");
            try {
                Files.writeString(tempFile, "profiles: {}\n");
                profileLoader.loadCustomProfiles(tempFile);
            } finally {
                Files.deleteIfExists(tempFile);
            }
            ProfileLoader.Profile defaults = new ProfileLoader.Profile("p", null, null, null);
            Assertions.assertThat(defaults.description()).isEmpty();
            Assertions.assertThat(defaults.fuzzers()).isEmpty();
            Assertions.assertThat(defaults.extendsProfiles()).isEmpty();
            Assertions.assertThat(defaults.displayDescription()).isEmpty();
        }
    }
}
