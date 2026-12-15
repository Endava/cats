package com.endava.cats.command;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.FuzzingData;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.BooleanSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;

@QuarkusTest
class DisruptiveOperationClassifierTest {

    @ParameterizedTest
    @CsvSource({
            "POST,/api/v1/logout,true",
            "POST,/auth/logout/all,true",
            "POST,/auth/sign-out,true",
            "PUT,/users/me/password,true",
            "PATCH,/users/{id}/password,true",
            "POST,/tokens/revoke,true",
            "DELETE,/users/me,true",
            "DELETE,/api/v1/users/self,true",
            "DELETE,/api/v1/sessions,true",
            "DELETE,/api/v1/tokens/{tokenId},true",
            "POST,/admin/maintenance,true",
            "POST,/admin/maintenance/enable,true",
            "POST,/system/shutdown,true",
            "POST,/db/reset,true",
            "DELETE,/cache/flush,true",
            "POST,/sys/seal,true",
            "POST,/sys/step-down,true",
            "POST,/auth/token/revoke-self,true",
            "POST,/sys/leases/revoke-prefix/{prefix},true",
            "POST,/sys/namespaces/api-lock/lock,true",
            "POST,/cluster/freeze,true",
            "POST,/node/drain,true",
            "POST,/cluster/suspend,true",
            "POST,/sys/unseal,false",
            "POST,/sys/namespaces/api-lock/unlock,false",
            "GET,/sys/seal-status,false",
            "GET,/users/me,false",
            "GET,/api/v1/logout,false",
            "HEAD,/users/me,false",
            "OPTIONS,/api/v1/logout,false",
            "POST,/users,false",
            "DELETE,/users/{id},false",
            "PUT,/items/{id},false",
            "POST,/orders,false",
            "PATCH,/products/{id},false"
    })
    void shouldClassifyPathAndMethodDisruptiveness(HttpMethod method, String path, boolean expected) {
        FuzzingData data = FuzzingData.builder().method(method).path(path).build();

        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(data)).isEqualTo(expected);
    }

    @Test
    void shouldDetectMaintenanceToggleInWriteRequestSchemasOnly() {
        Map<String, Schema> maintenanceSchema = Map.of(
                "title", new StringSchema(),
                "maintenance#enabled", new BooleanSchema());
        FuzzingData postConsole = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/management/organizations/DEFAULT/console")
                .requestPropertyTypes(maintenanceSchema)
                .build();
        FuzzingData getConsole = FuzzingData.builder()
                .method(HttpMethod.GET)
                .path("/management/organizations/DEFAULT/console")
                .requestPropertyTypes(maintenanceSchema)
                .build();
        FuzzingData putSettings = FuzzingData.builder()
                .method(HttpMethod.PUT)
                .path("/admin/settings")
                .requestPropertyTypes(Map.of("maintenanceMode", new BooleanSchema()))
                .build();
        FuzzingData normalPost = FuzzingData.builder()
                .method(HttpMethod.POST)
                .path("/orders")
                .requestPropertyTypes(Map.of("enabled", new BooleanSchema(), "title", new StringSchema()))
                .build();

        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(postConsole)).isTrue();
        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(getConsole)).isFalse();
        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(putSettings)).isTrue();
        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(normalPost)).isFalse();
        Assertions.assertThat(DisruptiveOperationClassifier.isDisruptive(null)).isFalse();
    }
}
