package hotelbooking;

// The borders between the modules, checked by ArchUnit. Run them with the other tests: mvn -q test
// If someone makes BookingService use EmailNotificationSender directly, rule 1 fails and names the class.
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

@AnalyzeClasses(packages = "hotelbooking", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTests {

    // 1. Reservations may use other modules only through their public contracts.
    @ArchTest
    static final ArchRule reservationsUsesOnlyPublicContracts =
            noClasses().that().resideInAPackage("hotelbooking.reservations..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "hotelbooking.rooms.internal..", "hotelbooking.payments.internal..",
                            "hotelbooking.notifications.internal..");

    // 2. Rooms is at the bottom of the context map: it depends on nobody.
    @ArchTest
    static final ArchRule roomsDependsOnNoOtherModule =
            noClasses().that().resideInAPackage("hotelbooking.rooms..")
                    .should().dependOnClassesThat().resideInAnyPackage(
                            "hotelbooking.reservations..", "hotelbooking.payments..", "hotelbooking.notifications..");

    // 3. Arrows on the context map start at Reservations, so nothing may point back at it.
    @ArchTest
    static final ArchRule paymentsAndNotificationsDoNotDependOnReservations =
            noClasses().that().resideInAnyPackage("hotelbooking.payments..", "hotelbooking.notifications..")
                    .should().dependOnClassesThat().resideInAPackage("hotelbooking.reservations..");

    // 4. My extra rule: only Main (the wiring) may name internal classes of ANY module
    //    other than its own. The course says this in Step 5; this rule makes it checked.
    @ArchTest
    static final ArchRule onlyMainNamesOtherModulesInternals =
            noClasses().that().resideOutsideOfPackages("hotelbooking.rooms..")
                    .and().doNotHaveFullyQualifiedName("hotelbooking.Main")
                    .should().dependOnClassesThat().resideInAPackage("hotelbooking.rooms.internal..");
}
