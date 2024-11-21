package com.billforge.arch;

import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import jakarta.persistence.Entity;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Real ArchUnit rules (no Spring context, no Docker).
 *
 * The previous version only asserted that some beans existed. That could not
 * catch a controller reaching into a repository, which is exactly what the
 * UsageController used to do.
 */
@AnalyzeClasses(packages = "com.billforge")
public class ArchitectureRulesTest {

    @ArchTest
    static final ArchRule controllers_must_not_access_repositories =
            noClasses()
                    .that().resideInAPackage("..controller..")
                    .should().dependOnClassesThat().resideInAPackage("..repository..");

    @ArchTest
    static final ArchRule repositories_must_not_depend_on_services_or_controllers =
            noClasses()
                    .that().resideInAPackage("..repository..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage("..service..", "..controller..");

    @ArchTest
    static final ArchRule services_must_not_depend_on_controllers =
            noClasses()
                    .that().resideInAPackage("..service..")
                    .should().dependOnClassesThat().resideInAPackage("..controller..");

    /**
     * The tenant module owns tenant/plan data but must not reach into billing
     * persistence. Billing state is exposed through
     * {@link com.billforge.tenant.port.BillingLookupPort}, implemented by the
     * billing module.
     */
    @ArchTest
    static final ArchRule tenant_must_not_depend_on_billing_persistence =
            noClasses()
                    .that().resideInAPackage("com.billforge.tenant..")
                    .should().dependOnClassesThat()
                    .resideInAnyPackage(
                            "com.billforge.billing.repository..",
                            "com.billforge.billing.entity..");

    @ArchTest
    static final ArchRule shared_must_not_depend_on_controllers =
            noClasses()
                    .that().resideInAPackage("com.billforge.shared..")
                    .should().dependOnClassesThat().resideInAPackage("..controller..");

    @ArchTest
    static final ArchRule jpa_entities_live_in_entity_packages =
            classes()
                    .that().areAnnotatedWith(Entity.class)
                    .and().doNotHaveSimpleName("OutboxEvent")
                    .should().resideInAPackage("..entity..");
}
