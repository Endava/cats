package com.endava.cats.archunit;

import com.endava.cats.command.CatsCommand;
import com.endava.cats.fuzzer.portfolio.api.PortfolioLinter;
import com.endava.cats.generator.format.api.InvalidDataFormatGenerator;
import com.endava.cats.generator.format.api.OpenAPIFormat;
import com.endava.cats.generator.format.api.ValidDataFormatGenerator;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import picocli.CommandLine;

import java.lang.annotation.Annotation;

import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

final class ArchUnitSupport {

    private static final String CATS_PACKAGE_PREFIX = "com.endava.cats.";
    private static final String REFLECTION_CONFIG_CLASS_NAME = "com.endava.cats.ReflectionConfig";
    private static final Set<String> NON_SERIALIZED_COMMAND_MODELS = Set.of(
            "CommandContext",
            "ConfigOptions"
    );

    private ArchUnitSupport() {
    }

    static DescribedPredicate<JavaClass> isProductionClass() {
        return DescribedPredicate.describe("reside in production sources",
                javaClass -> javaClass.getSource()
                        .map(source -> !source.getUri().toString().contains("/test-classes/"))
                        .orElse(true));
    }

    static DescribedPredicate<JavaClass> isConcreteClass() {
        return DescribedPredicate.describe("are concrete classes",
                javaClass -> !javaClass.isInterface()
                        && !javaClass.isEnum()
                        && !javaClass.isRecord()
                        && !javaClass.isAnonymousClass()
                        && !javaClass.isMemberClass()
                        && !javaClass.getModifiers().contains(JavaModifier.ABSTRACT));
    }

    static DescribedPredicate<JavaClass> isPortfolioLinterImplementation() {
        return DescribedPredicate.describe("implement PortfolioLinter",
                javaClass -> javaClass.isAssignableTo(PortfolioLinter.class));
    }

    static DescribedPredicate<JavaClass> isAnnotatedWithAny(Set<Class<? extends Annotation>> annotations) {
        return DescribedPredicate.describe("are annotated with a fuzzer or linter stereotype",
                javaClass -> annotations.stream().anyMatch(javaClass::isAnnotatedWith));
    }

    static DescribedPredicate<JavaClass> isFormatGeneratorImplementation() {
        return DescribedPredicate.describe("implement a format generator interface",
                javaClass -> javaClass.isAssignableTo(ValidDataFormatGenerator.class)
                        || javaClass.isAssignableTo(InvalidDataFormatGenerator.class)
                        || javaClass.isAssignableTo(OpenAPIFormat.class));
    }

    static DescribedPredicate<JavaClass> isSerializableCommandModelRecord() {
        return DescribedPredicate.describe("are serializable command.model records",
                javaClass -> javaClass.isRecord()
                        && !javaClass.isMemberClass()
                        && !NON_SERIALIZED_COMMAND_MODELS.contains(javaClass.getSimpleName()));
    }

    static DescribedPredicate<JavaClass> isTopLevelJunitTestClass() {
        return DescribedPredicate.describe("declare JUnit test methods",
                javaClass -> !javaClass.isAnnotatedWith(Nested.class)
                        && !javaClass.getModifiers().contains(JavaModifier.ABSTRACT)
                        && javaClass.getMethods().stream().anyMatch(method ->
                                method.isAnnotatedWith(Test.class) || method.isAnnotatedWith(ParameterizedTest.class)));
    }

    static ArchCondition<JavaClass> beRegisteredAsCatsSubcommand() {
        CommandLine.Command rootCommand = CatsCommand.class.getAnnotation(CommandLine.Command.class);
        Set<Class<?>> registeredSubcommands = Set.of(rootCommand.subcommands());
        String synopsis = String.join(" ", rootCommand.customSynopsis());

        return new ArchCondition<>("be registered in CatsCommand subcommands and customSynopsis") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                Class<?> reflected = item.reflect();
                CommandLine.Command command = reflected.getAnnotation(CommandLine.Command.class);
                boolean inSubcommands = registeredSubcommands.contains(reflected);
                boolean inSynopsis = command != null && synopsis.contains(command.name());
                if (!inSubcommands || !inSynopsis) {
                    String message = "%s must be listed in CatsCommand.subcommands (%s) and customSynopsis (%s)"
                            .formatted(item.getName(), inSubcommands, inSynopsis);
                    events.add(SimpleConditionEvent.violated(item, message));
                }
            }
        };
    }

    static ArchCondition<JavaClass> beListedInReflectionConfig() {
        Set<Class<?>> registered = registeredReflectionTargets();
        return new ArchCondition<>("be listed in ReflectionConfig @RegisterForReflection targets") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                if (!registered.contains(item.reflect())) {
                    events.add(SimpleConditionEvent.violated(item,
                            "%s must be registered in ReflectionConfig for GraalVM native image".formatted(item.getName())));
                }
            }
        };
    }

    static ArchCondition<JavaClass> haveTransitivelyCompleteReflectionTargets() {
        return new ArchCondition<>("transitively register every reachable com.endava.cats DTO/record/enum field type") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                Set<Class<?>> registered = registeredReflectionTargets();
                registered.stream()
                        .filter(target -> target.getName().startsWith(CATS_PACKAGE_PREFIX))
                        .forEach(target -> verifyReachableTypes(item, target, registered, events));
            }
        };
    }

    static ArchCondition<JavaClass> haveNoMutableInstanceFields() {
        return new ArchCondition<>("declare only final or @Inject instance fields") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaField field : item.getFields()) {
                    boolean isStatic = field.getModifiers().contains(JavaModifier.STATIC);
                    boolean isFinal = field.getModifiers().contains(JavaModifier.FINAL);
                    boolean isInjected = field.isAnnotatedWith(Inject.class);
                    if (!isStatic && !isFinal && !isInjected) {
                        events.add(SimpleConditionEvent.violated(item,
                                "%s has mutable non-injected field '%s'".formatted(item.getName(), field.getName())));
                    }
                }
            }
        };
    }

    private static Set<Class<?>> registeredReflectionTargets() {
        try {
            Class<?> reflectionConfig = Class.forName(REFLECTION_CONFIG_CLASS_NAME);
            RegisterForReflection annotation = reflectionConfig.getAnnotation(RegisterForReflection.class);
            return Arrays.stream(annotation.targets()).collect(Collectors.toUnmodifiableSet());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Failed to load " + REFLECTION_CONFIG_CLASS_NAME, e);
        }
    }

    private static void verifyReachableTypes(JavaClass owner, Class<?> target, Set<Class<?>> registered, ConditionEvents events) {
        Set<Class<?>> visited = new HashSet<>();
        inspectClassHierarchy(owner, target, target, registered, visited, events);
    }

    private static void inspectClassHierarchy(JavaClass owner, Class<?> root, Class<?> current,
                                              Set<Class<?>> registered, Set<Class<?>> visited, ConditionEvents events) {
        if (current == null || current == Object.class || !visited.add(current)) {
            return;
        }
        for (Field field : current.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers()) || field.isSynthetic()) {
                continue;
            }
            checkType(owner, root, field.getName(), field.getGenericType(), registered, events);
        }
        inspectClassHierarchy(owner, root, current.getSuperclass(), registered, visited, events);
    }

    private static void checkType(JavaClass owner, Class<?> root, String fieldName, Type type,
                                  Set<Class<?>> registered, ConditionEvents events) {
        switch (type) {
            case Class<?> clazz -> checkClassType(owner, root, fieldName, clazz, registered, events);
            case ParameterizedType parameterized -> {
                checkType(owner, root, fieldName, parameterized.getRawType(), registered, events);
                for (Type arg : parameterized.getActualTypeArguments()) {
                    checkType(owner, root, fieldName, arg, registered, events);
                }
            }
            case GenericArrayType arrayType -> checkType(owner, root, fieldName, arrayType.getGenericComponentType(), registered, events);
            case WildcardType wildcard -> {
                for (Type bound : wildcard.getUpperBounds()) {
                    checkType(owner, root, fieldName, bound, registered, events);
                }
                for (Type bound : wildcard.getLowerBounds()) {
                    checkType(owner, root, fieldName, bound, registered, events);
                }
            }
            default -> {
                // Type variables and other unmatched types have no concrete class to check.
            }
        }
    }

    private static void checkClassType(JavaClass owner, Class<?> root, String fieldName, Class<?> clazz,
                                       Set<Class<?>> registered, ConditionEvents events) {
        if (clazz.isArray()) {
            checkClassType(owner, root, fieldName, clazz.getComponentType(), registered, events);
            return;
        }
        if (!clazz.getName().startsWith(CATS_PACKAGE_PREFIX)) {
            return;
        }
        if (clazz.isInterface() || Modifier.isAbstract(clazz.getModifiers())) {
            return;
        }
        if (!registered.contains(clazz)) {
            String message = "%s.%s references %s which is missing from ReflectionConfig"
                    .formatted(root.getSimpleName(), fieldName, clazz.getName());
            events.add(SimpleConditionEvent.violated(owner, message));
        }
    }
}
