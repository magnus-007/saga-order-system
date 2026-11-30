package dev.sagaorders.inventory;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

/**
 * Enforces the package layout from spec section 4:
 * api -> application -> domain <- infrastructure, with domain free of framework code.
 */
@AnalyzeClasses(packages = "dev.sagaorders.inventory", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String BASE = "dev.sagaorders.inventory";

    @ArchTest
    static final ArchRule layers = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            // Layers stay empty until M1; without this the rule fails on an empty codebase.
            .withOptionalLayers(true)
            .layer("Api").definedBy(BASE + ".api..")
            .layer("Application").definedBy(BASE + ".application..")
            .layer("Domain").definedBy(BASE + ".domain..")
            .layer("Infrastructure").definedBy(BASE + ".infrastructure..")
            .whereLayer("Api").mayNotBeAccessedByAnyLayer()
            .whereLayer("Application").mayOnlyBeAccessedByLayers("Api", "Infrastructure")
            .whereLayer("Domain").mayOnlyBeAccessedByLayers("Api", "Application", "Infrastructure")
            .whereLayer("Infrastructure").mayNotBeAccessedByAnyLayer();

    @ArchTest
    static final ArchRule domainIsFrameworkFree = noClasses()
            .that().resideInAPackage(BASE + ".domain..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework..", "jakarta.persistence..", "org.apache.kafka..")
            .allowEmptyShould(true);
}
