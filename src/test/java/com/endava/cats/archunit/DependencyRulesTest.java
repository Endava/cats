package com.endava.cats.archunit;

import com.endava.cats.annotations.FieldFuzzer;
import com.endava.cats.annotations.HeaderFuzzer;
import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.Linter;
import com.endava.cats.annotations.PortfolioLinter;
import com.endava.cats.annotations.SpecialFuzzer;
import com.endava.cats.command.CatsCommand;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.special.FunctionalFlowFuzzer;
import com.endava.cats.fuzzer.special.mutators.api.Mutator;
import com.endava.cats.io.RateLimitRetryPolicy;
import com.endava.cats.util.CatsRandom;
import com.endava.cats.util.ConsoleUtils;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.quarkus.arc.Unremovable;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

import static com.endava.cats.archunit.ArchUnitSupport.beListedInReflectionConfig;
import static com.endava.cats.archunit.ArchUnitSupport.beRegisteredAsCatsSubcommand;
import static com.endava.cats.archunit.ArchUnitSupport.haveNoMutableInstanceFields;
import static com.endava.cats.archunit.ArchUnitSupport.haveTransitivelyCompleteReflectionTargets;
import static com.endava.cats.archunit.ArchUnitSupport.isAnnotatedWithAny;
import static com.endava.cats.archunit.ArchUnitSupport.isConcreteClass;
import static com.endava.cats.archunit.ArchUnitSupport.isFormatGeneratorImplementation;
import static com.endava.cats.archunit.ArchUnitSupport.isPortfolioLinterImplementation;
import static com.endava.cats.archunit.ArchUnitSupport.isProductionClass;
import static com.endava.cats.archunit.ArchUnitSupport.isSerializableCommandModelRecord;
import static com.endava.cats.archunit.ArchUnitSupport.isTopLevelJunitTestClass;
import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaAccess.Predicates.targetOwner;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.lang.conditions.ArchConditions.have;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.DependencyRules.NO_CLASSES_SHOULD_DEPEND_UPPER_PACKAGES;
import static com.tngtech.archunit.library.GeneralCodingRules.ACCESS_STANDARD_STREAMS;
import static com.tngtech.archunit.library.GeneralCodingRules.DEPRECATED_API_SHOULD_NOT_BE_USED;
import static com.tngtech.archunit.library.GeneralCodingRules.testClassesShouldResideInTheSamePackageAsImplementation;

@AnalyzeClasses(packages = "com.endava.cats")
class DependencyRulesTest {

    @ArchTest
    static final ArchRule noInterfaceNamingForInterfaces =
            noClasses()
                    .that()
                    .areInterfaces()
                    .should()
                    .haveNameMatching(".*Interface");

    @ArchTest
    static final ArchRule interfacesMustNotBePlacedInImplementationPackages =
            noClasses()
                    .that()
                    .resideInAPackage("..impl..")
                    .should()
                    .beInterfaces();

    @ArchTest
    static final ArchRule fieldsFuzzersShouldBeSuffixed =
            classes()
                    .that()
                    .resideInAPackage("..fields..")
                    .and()
                    .areAnnotatedWith(FieldFuzzer.class)
                    .should()
                    .haveSimpleNameEndingWith("Fuzzer");

    @ArchTest
    static final ArchRule headersFuzzersShouldBeSuffixed =
            classes()
                    .that()
                    .resideInAPackage("..headers..")
                    .and()
                    .areAnnotatedWith(HeaderFuzzer.class)
                    .should()
                    .haveSimpleNameEndingWith("HeadersFuzzer");

    @ArchTest
    static final ArchRule httpFuzzersShouldBeSuffixed =
            classes()
                    .that()
                    .resideInAPackage("..http..")
                    .and()
                    .areAnnotatedWith(HttpFuzzer.class)
                    .should()
                    .haveSimpleNameEndingWith("Fuzzer");

    @ArchTest
    static final ArchRule lintersShouldBeSuffixed =
            classes()
                    .that()
                    .resideInAPackage("..contract..")
                    .and()
                    .areAnnotatedWith(Linter.class)
                    .should()
                    .haveSimpleNameEndingWith("Linter");

    @ArchTest
    static final ArchRule portfolioLintersShouldBeSuffixed =
            classes()
                    .that()
                    .resideInAPackage("..portfolio..")
                    .and()
                    .areAnnotatedWith(PortfolioLinter.class)
                    .should()
                    .haveSimpleNameEndingWith("PortfolioLinter");

    @ArchTest
    static final ArchRule concreteFieldFuzzersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.fields..")
                    .and().areAssignableTo(Fuzzer.class)
                    .should().beAnnotatedWith(FieldFuzzer.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Fuzzer");

    @ArchTest
    static final ArchRule concreteHeaderFuzzersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.headers..")
                    .and().areAssignableTo(Fuzzer.class)
                    .should().beAnnotatedWith(HeaderFuzzer.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("HeadersFuzzer");

    @ArchTest
    static final ArchRule concreteHttpFuzzersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.http..")
                    .and().areAssignableTo(Fuzzer.class)
                    .should().beAnnotatedWith(HttpFuzzer.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Fuzzer");

    @ArchTest
    static final ArchRule concreteContractLintersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.contract..")
                    .and().areAssignableTo(Fuzzer.class)
                    .should().beAnnotatedWith(Linter.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Linter");

    @ArchTest
    static final ArchRule concretePortfolioLintersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.portfolio..")
                    .and(isPortfolioLinterImplementation())
                    .should().beAnnotatedWith(PortfolioLinter.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("PortfolioLinter");

    @ArchTest
    static final ArchRule concreteSpecialFuzzersMustBeRegistered =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.special..")
                    .and().areAssignableTo(Fuzzer.class)
                    .should().beAnnotatedWith(SpecialFuzzer.class)
                    .andShould().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Fuzzer");

    @ArchTest
    static final ArchRule abstractFuzzersAndLintersMustNotCarryCdiOrStereotypes =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAPackage("..fuzzer..")
                    .and().haveModifier(JavaModifier.ABSTRACT)
                    .and().areNotInterfaces()
                    .should().beAnnotatedWith(Singleton.class)
                    .orShould().beAnnotatedWith(ApplicationScoped.class)
                    .orShould().beAnnotatedWith(FieldFuzzer.class)
                    .orShould().beAnnotatedWith(HeaderFuzzer.class)
                    .orShould().beAnnotatedWith(HttpFuzzer.class)
                    .orShould().beAnnotatedWith(Linter.class)
                    .orShould().beAnnotatedWith(PortfolioLinter.class)
                    .orShould().beAnnotatedWith(SpecialFuzzer.class);

    @ArchTest
    static final ArchRule concreteMutatorsMustBeSingletonAndSuffixed =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..fuzzer.special.mutators.impl..")
                    .and().areAssignableTo(Mutator.class)
                    .should().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Mutator");

    @ArchTest
    static final ArchRule concreteFormatGeneratorsMustBeSingletonAndSuffixed =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("..generator.format.impl..")
                    .and(isFormatGeneratorImplementation())
                    .should().beAnnotatedWith(Singleton.class)
                    .andShould().haveSimpleNameEndingWith("Generator");

    @ArchTest
    static final ArchRule argumentClassesMustBeSingleton =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and().resideInAPackage("com.endava.cats.args")
                    .and().haveSimpleNameEndingWith("Arguments")
                    .should().beAnnotatedWith(Singleton.class);

    @ArchTest
    static final ArchRule subcommandsMustBeUnremovableAndRegistered =
            classes()
                    .that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.command")
                    .and().areAnnotatedWith(CommandLine.Command.class)
                    .and().areNotAssignableFrom(CatsCommand.class)
                    .should().beAnnotatedWith(Unremovable.class)
                    .andShould().haveSimpleNameEndingWith("Command")
                    .andShould(beRegisteredAsCatsSubcommand());

    @ArchTest
    static final ArchRule dontRelyOnUpperPackages = NO_CLASSES_SHOULD_DEPEND_UPPER_PACKAGES;

    @ArchTest
    static final ArchRule dontUseDeprecatedApis = DEPRECATED_API_SHOULD_NOT_BE_USED;

    @ArchTest
    static final ArchRule testClassesInSamePackage = testClassesShouldResideInTheSamePackageAsImplementation();

    @ArchTest
    static final ArchRule noClassShouldDependOnModelUtils =
            noClasses().that()
                    .resideInAPackage("..")
                    .and()
                    .areNotAssignableFrom("com.endava.cats.util.CatsModelUtils")
                    .should()
                    .accessClassesThat()
                    .resideInAPackage("org.openapitools.codegen.utils");

    @ArchTest
    static final ArchRule noClassesShouldUseConcreteSchemas =
            noClasses().that(isProductionClass())
                    .and()
                    .areNotAssignableFrom("com.endava.cats.util.CatsModelUtils")
                    .and()
                    .areNotAssignableFrom("com.endava.cats.util.external.ModelUtils")
                    .and()
                    .areNotAssignableFrom("com.endava.cats.ReflectionConfig")
                    .should()
                    .dependOnClassesThat(new DescribedPredicate<>("not using extensions of Schema") {
                        @Override
                        public boolean test(JavaClass javaClass) {
                            return !javaClass.getSimpleName().equalsIgnoreCase("Schema") &&
                                    javaClass.isAssignableTo(Schema.class);
                        }
                    });

    @ArchTest
    static final ArchRule noUncontrolledRandomness =
            noClasses()
                    .that(isProductionClass())
                    .and().areNotAssignableFrom(CatsRandom.class)
                    .should().callMethod(Math.class, "random")
                    .orShould().dependOnClassesThat(equivalentTo(ThreadLocalRandom.class).or(equivalentTo(SplittableRandom.class)))
                    .orShould().callConstructorWhere(targetOwner(equivalentTo(Random.class)))
                    .orShould().callMethodWhere(targetOwner(equivalentTo(Random.class)).and(target(name("from"))));

    @ArchTest
    static final ArchRule noSystemDefaultClockNow =
            noClasses()
                    .that(isProductionClass())
                    .should().callMethod(LocalDate.class, "now")
                    .orShould().callMethod(LocalDateTime.class, "now")
                    .orShould().callMethod(OffsetDateTime.class, "now")
                    .orShould().callMethod(ZonedDateTime.class, "now");

    @ArchTest
    static final ArchRule noStandardStreamsOutsideConsoleUtils =
            noClasses()
                    .that(isProductionClass())
                    .and().areNotAssignableFrom(ConsoleUtils.class)
                    .and().areNotAssignableFrom("com.endava.cats.logging.ConsolePrettyLogger")
                    .and().areNotAssignableFrom("com.endava.cats.command.ExecutionInterruptGuard")
                    .should(ACCESS_STANDARD_STREAMS);

    @ArchTest
    static final ArchRule noDirectSlf4jOrJulLoggers =
            noClasses()
                    .that(isProductionClass())
                    .and().resideOutsideOfPackages("com.endava.cats.logging..", "com.endava.cats.util.external..")
                    .should().callMethodWhere(targetOwner(equivalentTo(LoggerFactory.class)).and(target(name("getLogger"))))
                    .orShould().callMethodWhere(targetOwner(equivalentTo(Logger.class)).and(target(name("getLogger"))));

    @ArchTest
    static final ArchRule noThreadSleepOutsideAllowlist =
            noClasses()
                    .that(isProductionClass())
                    .and().areNotAssignableFrom(RateLimitRetryPolicy.class)
                    .and().areNotAssignableFrom(FunctionalFlowFuzzer.class)
                    .should().callMethodWhere(targetOwner(assignableTo(Thread.class)).and(target(name("sleep"))));

    @ArchTest
    static final ArchRule staticLintersAndRulesMustNotDependOnHttpOrPool =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAnyPackage("com.endava.cats.fuzzer.contract..", "com.endava.cats.fuzzer.portfolio..", "com.endava.cats.fuzzer.rules..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.endava.cats.io..", "com.endava.cats.auth..", "com.endava.cats.pool..");

    @ArchTest
    static final ArchRule tuiMustStayIsolatedFromEngineInternals =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.tui..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.endava.cats.io..", "com.endava.cats.fuzzer..", "com.endava.cats.command..",
                            "com.endava.cats.openapi..", "com.endava.cats.pool..", "com.endava.cats.report..");

    @ArchTest
    static final ArchRule modelMustNotDependOnRuntimeLayers =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.model..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.endava.cats.command..", "com.endava.cats.fuzzer..", "com.endava.cats.io..",
                            "com.endava.cats.pool..", "com.endava.cats.report..", "com.endava.cats.tui..", "com.endava.cats.args..");

    @ArchTest
    static final ArchRule dslAndStrategyMustStayPure =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAnyPackage("com.endava.cats.dsl..", "com.endava.cats.strategy..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("com.endava.cats.command..", "com.endava.cats.io..", "com.endava.cats.fuzzer..",
                            "com.endava.cats.report..", "com.endava.cats.pool..");

    @ArchTest
    static final ArchRule noOptionalGetInModernPackages =
            noClasses()
                    .that(isProductionClass())
                    .and().resideInAnyPackage(
                            "com.endava.cats.fuzzer.portfolio..",
                            "com.endava.cats.fuzzer.rules..",
                            "com.endava.cats.config..",
                            "com.endava.cats.tui..",
                            "com.endava.cats.report.problem..",
                            "com.endava.cats.report.sarif..",
                            "com.endava.cats.report.har..",
                            "com.endava.cats.report.wfc..",
                            "com.endava.cats.openapi.diff..",
                            "com.endava.cats.openapi.overlay..",
                            "com.endava.cats.execution..",
                            "com.endava.cats.auth..",
                            "com.endava.cats.args..")
                    .should().callMethod(Optional.class, "get");

    @ArchTest
    static final ArchRule commandModelRecordsMustBeRegisteredInReflectionConfig =
            classes()
                    .that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.command.model")
                    .and(isSerializableCommandModelRecord())
                    .should(beListedInReflectionConfig());

    @ArchTest
    static final ArchRule reflectionConfigMustBeTransitivelyComplete =
            classes()
                    .that().haveNameMatching("com\\.endava\\.cats\\.ReflectionConfig")
                    .should(haveTransitivelyCompleteReflectionTargets());

    @ArchTest
    static final ArchRule concreteFuzzersAndLintersMustNotHaveMutableInstanceFields =
            classes()
                    .that(isProductionClass())
                    .and(isConcreteClass())
                    .and(isAnnotatedWithAny(Set.of(
                            FieldFuzzer.class, HeaderFuzzer.class, HttpFuzzer.class,
                            Linter.class, PortfolioLinter.class)))
                    .should(haveNoMutableInstanceFields());

    @ArchTest
    static final ArchRule allUtilClassesAbstract =
            classes().that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.util")
                    .and().haveSimpleNameContaining("Util")
                    .should()
                    .haveModifier(JavaModifier.ABSTRACT);

    @ArchTest
    static final ArchRule utilClassesHaveOnlyStaticMethods =
            classes().that(isProductionClass())
                    .and().resideInAPackage("com.endava.cats.util")
                    .and().haveSimpleNameContaining("Util")
                    .should(have(DescribedPredicate.describe("only have static methods",
                            javaClass -> javaClass.getMethods().stream().filter(method -> method.getModifiers().contains(JavaModifier.STATIC)).count() == javaClass.getMethods().size())));

    @ArchTest
    static final ArchRule junitTestClassesMustEndWithTest =
            classes()
                    .that(isTopLevelJunitTestClass())
                    .should().haveSimpleNameEndingWith("Test");

    @ArchTest
    static final ArchRule testClassesAnnotatedWithQuarkusTest = classes()
            .that().haveSimpleNameEndingWith("Test")
            .and().haveSimpleNameNotContaining("DependencyRulesTest")
            .should().beAnnotatedWith(QuarkusTest.class);

    /** Without them, the native image silently loses keywords of the contract, such as the extensions of Swagger 2.0 schemas. */
    @Test
    void swaggerMixinsMustBeRegisteredInReflectionConfig() {
        classes().that().haveSimpleNameEndingWith("Mixin").should(beListedInReflectionConfig())
                .check(new ClassFileImporter().importPackages("io.swagger.v3.core.jackson.mixin", "io.swagger.jackson.mixin"));
    }
}
