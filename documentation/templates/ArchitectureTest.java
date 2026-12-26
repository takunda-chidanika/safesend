// Copy to src/test/java/com/safesend/<service>/ArchitectureTest.java
// Needs the test dependency com.tngtech.archunit:archunit-junit5
package com.safesend.wallet;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.simpleName;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.safesend.wallet", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsPlainJava = noClasses().that().resideInAnyPackage("..domain..", "..enums..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta.persistence..", "org.apache.kafka..",
                    "..controller..", "..dto..", "..service..", "..repository..", "..entity..",
                    "..messaging..", "..client..", "..config..", "..exception..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule servicesDoNotKnowTheirCallers = noClasses().that().resideInAPackage("..service..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..controller..", "..messaging..", "..config..", "..exception..")
            .allowEmptyShould(true);

    /** The user ID travels as an ordinary parameter. A service that reads it from Spring Security would fail for Kafka. */
    @ArchTest
    static final ArchRule onlyTheEdgeKnowsSpringSecurity = noClasses()
            .that().resideOutsideOfPackages("..controller..", "..exception..", "..config..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework.security..", "com.nimbusds..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule requestsGoThroughServices = noClasses()
            .that().resideInAnyPackage("..controller..", "..dto..")
            .should().dependOnClassesThat().resideInAnyPackage("..repository..", "..client..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule callersUseServiceInterfaces = noClasses()
            .that().resideOutsideOfPackage("..service.impl..")
            .should().dependOnClassesThat().resideInAPackage("..service.impl..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule entitiesStayInRepositories = noClasses()
            .that().resideOutsideOfPackages("..entity..", "..repository..")
            .should().dependOnClassesThat().resideInAPackage("..entity..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule dataAccessKnowsNoUpperLayer = noClasses()
            .that().resideInAnyPackage("..entity..", "..repository..", "..client..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..controller..", "..dto..", "..service..", "..messaging..", "..config..", "..exception..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule messagingUsesOnlyTheOutbox = noClasses()
            .that().resideInAPackage("..messaging..")
            .should().dependOnClassesThat(resideInAPackage("..client..")
                    .or(resideInAPackage("..repository..").and(not(simpleName("OutboxQueue")))))
            .allowEmptyShould(true);
}
