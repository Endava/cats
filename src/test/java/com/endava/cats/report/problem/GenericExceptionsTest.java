package com.endava.cats.report.problem;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@QuarkusTest
class GenericExceptionsTest {

    @ParameterizedTest
    @CsvSource({"NullPointerException,true", "java.lang.NullPointerException,true", "System.ArgumentNullException,true",
            "builtins.ValueError,true", "Error,true", "NoMethodError,true", "java.util.regex.PatternSyntaxException,false",
            "NoSuchJobException,false", "ORD-17,false", "0x80004005,false", "type-1a2b3c4d5e6f,false",
            "IllegalStateException ORD-17,false", "'',false"})
    void shouldRecognizeOnlyGenericClassesBySimpleName(String code, boolean generic) {
        Assertions.assertThat(GenericExceptions.isGeneric(code)).isEqualTo(generic);
    }
}
