package com.endava.cats.pool;

import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.WordUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@QuarkusTest
class AliasMatcherIndexTest {
    private static final List<String> WORDS = List.of("order", "orders", "item", "form", "view", "column", "email", "method",
            "authentication", "lang", "language", "category", "categories", "child", "children", "index", "indices", "v2", "group2",
            "user", "username", "token", "address", "company", "status", "addressesOf", "key", "a", "box", "boxes");
    private static final List<String> SUFFIXES = List.of("", "Id", "Ids", "Uuid", "Token", "Name", "2", "42Id", "Code", "s");
    private static final List<String> TARGET_PATHS = List.of("/orders", "/orders/{orderId}", "/v2/{id}", "/group2/{group2Id}",
            "/categories/{category}/items/{item}", "/form-columns/{formColumn}", "/children/{child}", "/{lang}");

    private List<ResourceInstance> resources;
    private AliasMatcherIndex index;

    @BeforeEach
    void setup() {
        CatsRandom.initRandom(42);
        resources = new ArrayList<>();
        index = new AliasMatcherIndex(resources);
    }

    @Test
    void shouldFindEverySimilarAliasFoundByComparingAllStoredValues() {
        List<TargetField> targets = IntStream.range(0, 300).mapToObj(_ -> randomTarget()).toList();
        int similar = 0;
        for (int round = 0; round < 4; round++) {
            IntStream.range(0, 10).forEach(_ -> store(randomResource()));
            for (TargetField target : targets) {
                similar += assertSameAsFullScan(TARGET_PATHS.get(target.path().length() % TARGET_PATHS.size()), target);
            }
        }
        Assertions.assertThat(similar).isGreaterThan(1_000);
    }

    @ParameterizedTest
    @CsvSource({"orderId,/orders/{orderId},orderId,100", "orders,/x,order,90", "formViewColumn,/x,formColumn,85", "order12Id,/orders/{id},id,80",
            "v23id,/v2/{id},id,80", "languages,/x,lang,50", "username,/x,username,30", "colour,/x,shape,0"})
    void shouldKeepTheSimilarityOfEachKindOfMatch(String storedName, String targetPath, String targetName, int similarity) {
        StoredValue value = new StoredValue("value", "response.body.$." + storedName, Set.of(ResourceSemanticNaming.normalize(storedName)));
        store(resource(Map.of(storedName, value)));

        AliasMatcherIndex.Matcher matcher = index.matcherFor(targetPath, target(targetName));

        Assertions.assertThat(matcher.match(value).similarity()).isEqualTo(similarity);
    }

    @Test
    void shouldForgetNamesOfEvictedResourcesOnceTheLimitIsReached() {
        store(resource(Map.of("orderId", value("orderId"))));
        resources.clear();
        ReflectionTestUtils.setField(index, "aliasLimit", 1);
        StoredValue customer = value("customerId");
        store(resource(Map.of("customerId", customer)));

        Assertions.assertThat((List<?>) ReflectionTestUtils.getField(index, "aliases")).hasSameSizeAs(customer.aliases());
        Assertions.assertThat(index.matcherFor("/x", target("customerId")).match(customer).similarity()).isEqualTo(100);
        index.clear();
        Assertions.assertThat(index.matcherFor("/x", target("customerId")).matchingAliases()).isEmpty();
    }

    @Test
    void shouldReturnMatchingValuesInStoredOrder() {
        Map<String, StoredValue> values = new LinkedHashMap<>();
        List.of("zebra", "apple", "mango").forEach(name -> values.put(name, new StoredValue(name, "response.body.$." + name, Set.of(name, "fruit"))));
        ResourceInstance resource = resource(values);

        Assertions.assertThat(resource.valuesWithAnyAlias(Set.of("mango", "zebra"))).extracting(StoredValue::value).containsExactly("zebra", "mango");
        Assertions.assertThat(resource.deleted().valuesWithAnyAlias(Set.of("fruit", "a", "b", "c", "d"))).hasSize(3);
        Assertions.assertThat(resource.valuesWithAnyAlias(Set.of("other"))).isEmpty();
    }

    private int assertSameAsFullScan(String targetPath, TargetField target) {
        AliasMatcherIndex.Matcher matcher = index.matcherFor(targetPath, target);
        int similar = 0;
        for (ResourceInstance resource : resources) {
            List<StoredValue> expected = resource.values().values().stream()
                    .filter(value -> ResourceSemanticNaming.nameSimilarity(value, matcher.context()) > 0).toList();
            Assertions.assertThat(resource.valuesWithAnyAlias(matcher.matchingAliases())).as("%s %s", targetPath, target).containsSubsequence(expected);
            Assertions.assertThat(resource.values().values()).allSatisfy(value ->
                    Assertions.assertThat(matcher.match(value)).isEqualTo(matchByComparingAllNames(value, matcher.context())));
            similar += expected.size();
        }
        return similar;
    }

    private static ResourceSemanticNaming.NameMatch matchByComparingAllNames(StoredValue value, ResourceSemanticNaming.TargetMatchContext context) {
        Set<String> shared = value.aliases().stream().filter(context.targetAliases()::contains).collect(Collectors.toSet());
        return new ResourceSemanticNaming.NameMatch(ResourceSemanticNaming.nameSimilarity(value, context),
                shared.stream().mapToInt(String::length).max().orElse(0), !shared.isEmpty(),
                !Collections.disjoint(value.aliases(), context.targetSingulars()),
                shared.stream().anyMatch(alias -> Collections.disjoint(WordUtils.nounForms(alias), ResourceSemanticNaming.SIMPLE_IDENTIFIERS)));
    }

    private void store(ResourceInstance resource) {
        resources.add(resource);
        index.register(resource);
    }

    private static ResourceInstance randomResource() {
        Map<String, StoredValue> values = new LinkedHashMap<>();
        IntStream.range(0, 30).mapToObj(_ -> randomPath()).forEach(path -> values.put(path, value(path)));
        return resource(values);
    }

    private static ResourceInstance resource(Map<String, StoredValue> values) {
        return new ResourceInstance(1, "/orders", HttpMethod.POST, values, false, true);
    }

    private static StoredValue value(String path) {
        String name = path.substring(path.lastIndexOf('.') + 1);
        return new StoredValue("value", "response.body.$." + path, ResourceSemanticNaming.semanticAliases(path, name));
    }

    private static TargetField randomTarget() {
        String path = randomPath().replace('.', '#').replace("[]", "");
        RequestTarget.Location location = pick(List.of(RequestTarget.Location.values()));
        return new TargetField(path, path.substring(path.lastIndexOf('#') + 1), location, ValueShape.STRING);
    }

    private static TargetField target(String name) {
        return new TargetField(name, name, RequestTarget.Location.PATH, ValueShape.STRING);
    }

    private static String randomPath() {
        String path = randomName();
        return switch (CatsRandom.instance().nextInt(3)) {
            case 0 -> path;
            case 1 -> randomName() + "." + path;
            default -> randomName() + "[]." + path;
        };
    }

    private static String randomName() {
        String first = pick(WORDS);
        String second = CatsRandom.instance().nextBoolean() ? pick(WORDS) : "";
        return first + (second.isEmpty() ? "" : Character.toUpperCase(second.charAt(0)) + second.substring(1)) + pick(SUFFIXES);
    }

    private static <T> T pick(List<T> candidates) {
        return candidates.get(CatsRandom.instance().nextInt(candidates.size()));
    }
}
