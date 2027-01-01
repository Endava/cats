package com.endava.cats.report.error.fields;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

@QuarkusTest
class ErrorTypeFieldsTest {

    private static final ErrorFieldRoles NO_ROLES = _ -> Optional.empty();

    @Test
    void shouldRankWellKnownRoleBasedAndVariableFields() {
        Map<String, ErrorFieldRole> map = Map.of(
                "statusCode", ErrorFieldRole.TYPE,
                "reasonCode", ErrorFieldRole.TYPE,
                "faultKind", ErrorFieldRole.TYPE,
                "ignored", ErrorFieldRole.VARIABLE);
        ErrorFieldRoles roles = key -> Optional.ofNullable(map.get(key));

        JsonObject empty = JsonParser.parseString("{\"ignored\":\"ERR\",\"nested\":{},\"blank\":\"   \",\"statusCode\":500}").getAsJsonObject();
        Assertions.assertThat(ErrorTypeFields.choose(empty, roles)).isEqualTo(ErrorTypeFields.ErrorType.EMPTY);

        JsonObject codeOverKind = JsonParser.parseString("{\"faultKind\":\"IO\",\"reasonCode\":\"E_TIMEOUT\"}").getAsJsonObject();
        ErrorTypeFields.ErrorType chosenCode = ErrorTypeFields.choose(codeOverKind, roles);
        Assertions.assertThat(chosenCode.value()).isEqualTo("E_TIMEOUT");
        Assertions.assertThat(chosenCode.fromCodeField()).isTrue();

        JsonObject kindOnly = JsonParser.parseString("{\"faultKind\":\"IO\"}").getAsJsonObject();
        Assertions.assertThat(ErrorTypeFields.choose(kindOnly, roles).value()).isEqualTo("IO");

        JsonObject exceptionWithCode = JsonParser.parseString(
                "{\"exception\":\"IllegalArgumentException\",\"errorCode\":\"BAD_ARG\",\"type\":\"https://api.example/problems/bad-arg\"}").getAsJsonObject();
        ErrorTypeFields.ErrorType exc = ErrorTypeFields.choose(exceptionWithCode, NO_ROLES);
        Assertions.assertThat(exc.value()).isEqualTo("IllegalArgumentException");
        Assertions.assertThat(exc.additionalCode()).isEqualTo("BAD_ARG");
        Assertions.assertThat(exc.problemType()).isEqualTo("https://api.example/problems/bad-arg");
    }

    @Test
    void shouldPreferTitleForProblemTypeUrisAndRespectVariableTypeRole() {
        JsonObject problem = JsonParser.parseString(
                "{\"type\":\"about:blank\",\"title\":\"Bad Request\",\"instance\":\"/orders/1\"}").getAsJsonObject();
        ErrorTypeFields.ErrorType chosen = ErrorTypeFields.choose(problem, NO_ROLES);
        Assertions.assertThat(chosen.value()).isEqualTo("Bad Request");
        Assertions.assertThat(chosen.fromCodeField()).isFalse();
        Assertions.assertThat(chosen.problemType()).isEmpty();

        JsonObject uriOnly = JsonParser.parseString("{\"type\":\"http://api.example/err\"}").getAsJsonObject();
        ErrorTypeFields.ErrorType uriChosen = ErrorTypeFields.choose(uriOnly, NO_ROLES);
        Assertions.assertThat(uriChosen.value()).isEqualTo("http://api.example/err");
        Assertions.assertThat(uriChosen.problemType()).isEqualTo("http://api.example/err");

        ErrorFieldRoles variableType = key -> "type".equals(key) ? Optional.of(ErrorFieldRole.VARIABLE) : Optional.empty();
        JsonObject withVarType = JsonParser.parseString(
                "{\"title\":\"Denied\",\"type\":\"https://api.example/problems/denied\"}").getAsJsonObject();
        Assertions.assertThat(ErrorTypeFields.choose(withVarType, variableType).problemType()).isEmpty();
    }

    @Test
    void shouldFilterNonProblemTypeUrisQueriesUserInfoAndOccurrencePaths() {
        Assertions.assertThat(ErrorTypeFields.problemType("plain-text", "", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://bad uri with spaces", "", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://api.example/err?id=1", "", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://user@api.example/err", "", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://api.example/orders/42", "https://api.example/orders/42", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://api.example/orders/42", "/orders/42", "")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("https://api.example/orders/42", "", "NotFoundException")).isEmpty();
        Assertions.assertThat(ErrorTypeFields.problemType("urn:problem:validation", "", "")).isEqualTo("urn:problem:validation");
        Assertions.assertThat(ErrorTypeFields.problemType("/problems/conflict", "", "")).isEqualTo("/problems/conflict");
    }
}
