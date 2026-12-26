// Copy to src/test/java/com/safesend/<service>/ArchitectureTest.java
// Needs the test dependency com.tngtech.archunit:archunit-junit5
package com.safesend.wallet;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "com.safesend.wallet", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsPlainJava = noClasses().that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta.persistence..", "org.apache.kafka..",
                    "..controller..", "..service..", "..repository..",
                    "..messaging..", "..client..", "..config..", "..exception..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule servicesDoNotKnowAdapters = noClasses().that().resideInAPackage("..service..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "..controller..", "..repository..", "..messaging..", "..client..", "..config..", "..exception..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule entrypointsGoThroughServices = noClasses()
            .that().resideInAnyPackage("..controller..", "..messaging..")
            .should().dependOnClassesThat().resideInAnyPackage("..repository..", "..client..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule outboundAdaptersStayApart = noClasses()
            .that().resideInAnyPackage("..repository..", "..client..")
            .should().dependOnClassesThat().resideInAnyPackage("..controller..", "..messaging..")
            .allowEmptyShould(true);
}
