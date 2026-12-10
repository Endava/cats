package com.endava.cats.http;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class RedirectLocationClassifierTest {

    @ParameterizedTest
    @CsvSource({
            "/login, true",
            "/WebGoat/login?error=true, true",
            "https://api.example.com/oauth2/authorize?client_id=1, true",
            "/auth/signin, true",
            "/authors/42, false",
            "/items/, false",
            "https://example.test?next=/login, false",
            "/login/with space#fragment, true",
            ", false",
            "'', false"
    })
    void shouldClassifyAuthRedirectLocations(String location, boolean expected) {
        Assertions.assertThat(RedirectLocationClassifier.isAuthRedirectLocation(location)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "http://api.example.com/items, /items/, true",
            "http://api.example.com/items/, /items, true",
            "http://api.example.com/items, http://api.example.com/items/, true",
            "http://api.example.com/items, http://other.example.com/items/, false",
            "http://api.example.com/items, /other/, false",
            "http://api.example.com:8080/items, http://api.example.com:8081/items/, false",
            "http://api.example.com/items, https://api.example.com/items/, false",
            "invalid URL, /items/, false",
            ", /items/, false",
            "'', /items/, false",
            "https://api.example.com/items, , false",
            "https://api.example.com/items, ' ', false"
    })
    void shouldDetectTrailingSlashRedirects(String requestUrl, String location, boolean expected) {
        Assertions.assertThat(RedirectLocationClassifier.isTrailingSlashRedirect(requestUrl, location)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "http://api.example.com/items, https://api.example.com/items, true",
            "https://api.example.com/items, http://api.example.com/items, false",
            "http://api.example.com/items, https://evil.example.com/items, false",
            "http://api.example.com/items, /items/, false",
            "http://api.example.com/items, mailto:admin@example.test, false"
    })
    void shouldDetectSchemeUpgradeRedirects(String requestUrl, String location, boolean expected) {
        Assertions.assertThat(RedirectLocationClassifier.isSchemeUpgradeRedirect(requestUrl, location)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "http://api.example.com/items, https://evil.example.com/p, true",
            "https://api.example.com/items, http://api.example.com/items, true",
            "http://api.example.com/items, file:///etc/passwd, true",
            "http://api.example.com/items, /items/, false",
            "http://api.example.com/items, https://api.example.com/items, false",
            "http://api.example.com/items, https://api.example.com:8443/items, true",
            "http://api.example.com:8080/items, https://api.example.com/items, true",
            "https://api.example.com:8443/items, https://api.example.com:8444/items, true",
            "https://api.example.com:8443/items, /items/, false",
            "https://api.example.com/items, , false",
            "https://api.example.com/items, ' ', false",
            "invalid URL, /items, false"
    })
    void shouldDetectCrossOriginOrDowngradeRedirects(String requestUrl, String location, boolean expected) {
        Assertions.assertThat(RedirectLocationClassifier.isCrossOriginOrDowngrade(requestUrl, location)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({
            "/WebGoat/login?next=%2Forders, redirect:/WebGoat/login",
            "https://Auth.Example.com/login?token=secret#frag, redirect:https://auth.example.com/login",
            "//Example.test/path, redirect:example.test/path",
            "https://Example.test, redirect:https://example.test/",
            "?page=1, redirect:/",
            "/path with space#anchor?query, redirect:/path with space",
            "/path with space, redirect:/path with space",
            "/path with space?page=1, redirect:/path with space",
            ", ''",
            "' ', ''"
    })
    void shouldNormalizeSignatureKeyWithoutQueryOrFragment(String location, String expected) {
        Assertions.assertThat(RedirectLocationClassifier.normalizeSignatureKey(location)).isEqualTo(expected);
    }
}
