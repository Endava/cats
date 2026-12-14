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
}
