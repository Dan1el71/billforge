package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.auth.repository.UserRepository;
import com.billforge.billing.entity.Subscription;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.TestDataBuilder;
import com.billforge.support.TestSchemaHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves schema-per-tenant isolation by querying the tenant repositories from
 * two different schemas. Assertions inspect real rows; a passing test means the
 * second tenant's data is invisible, not merely that no exception was thrown.
 */
@SpringBootTest(classes = BillforgeApplication.class)
@ActiveProfiles("test")
@DisplayName("Multi-Tenancy Integration Tests")
class MultiTenancyIntegrationTest {

    private static final Long TENANT_A = 101L;
    private static final Long TENANT_B = 102L;

    @Autowired
    private TestSchemaHelper testSchemaHelper;

    @Autowired
    private TestDataBuilder testDataBuilder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private SubscriptionRepository subscriptionRepository;

    private String schemaA;
    private String schemaB;

    @BeforeEach
    void setUp() {
        schemaA = testSchemaHelper.createFreshSchema();
        schemaB = testSchemaHelper.createFreshSchema();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        testSchemaHelper.dropSchema(schemaA);
        testSchemaHelper.dropSchema(schemaB);
    }

    private void useTenant(Long tenantId, String schema) {
        TenantContext.setTenantId(tenantId);
        TenantContext.setCurrentSchema(schema);
    }

    @Nested
    @DisplayName("Schema isolation")
    class SchemaIsolationTests {

        @Test
        @DisplayName("tenant A cannot see tenant B users")
        void tenantA_cannotSee_tenantB_users() {
            useTenant(TENANT_A, schemaA);
            testDataBuilder.user().email("alice@tenant-a.test").build();

            useTenant(TENANT_B, schemaB);
            testDataBuilder.user().email("bob@tenant-b.test").build();

            useTenant(TENANT_A, schemaA);
            assertEquals(1, userRepository.count(), "Tenant A must only see its own user");
            assertTrue(userRepository.findByEmail("alice@tenant-a.test").isPresent());
            assertFalse(userRepository.findByEmail("bob@tenant-b.test").isPresent(),
                    "Tenant B's user must not leak into tenant A");

            useTenant(TENANT_B, schemaB);
            assertEquals(1, userRepository.count(), "Tenant B must only see its own user");
            assertTrue(userRepository.findByEmail("bob@tenant-b.test").isPresent());
            assertFalse(userRepository.findByEmail("alice@tenant-a.test").isPresent(),
                    "Tenant A's user must not leak into tenant B");
        }

        @Test
        @DisplayName("tenant A cannot see tenant B subscriptions")
        void tenantA_cannotSee_tenantB_subscriptions() {
            useTenant(TENANT_A, schemaA);
            Subscription subA = testDataBuilder.subscription()
                    .plan(testDataBuilder.getFreePlan())
                    .status(SubscriptionStatus.ACTIVE)
                    .build();

            useTenant(TENANT_B, schemaB);
            Subscription subB = testDataBuilder.subscription()
                    .plan(testDataBuilder.getProPlan())
                    .status(SubscriptionStatus.TRIALING)
                    .build();

            useTenant(TENANT_A, schemaA);
            assertEquals(1, subscriptionRepository.count());
            Subscription reloadedA = subscriptionRepository.findAll().get(0);
            assertEquals(testDataBuilder.getFreePlan().getId(), reloadedA.getPlanId());
            assertEquals(SubscriptionStatus.ACTIVE, reloadedA.getStatus());

            useTenant(TENANT_B, schemaB);
            assertEquals(1, subscriptionRepository.count());
            Subscription reloadedB = subscriptionRepository.findAll().get(0);
            assertEquals(testDataBuilder.getProPlan().getId(), reloadedB.getPlanId());
            assertEquals(SubscriptionStatus.TRIALING, reloadedB.getStatus());
        }

        @Test
        @DisplayName("context clear removes both tenant id and schema")
        void contextClear_removesBothValues() {
            useTenant(TENANT_A, schemaA);

            assertNotNull(TenantContext.getTenantId());
            assertNotNull(TenantContext.getSchemaName());

            TenantContext.clear();

            assertNull(TenantContext.getTenantId());
            assertNull(TenantContext.getSchemaName());
            assertFalse(TenantContext.hasTenant());
        }

        @Test
        @DisplayName("schema names are unique across tests")
        void schemaNames_areUnique() {
            String schema1 = testSchemaHelper.createFreshSchema();
            String schema2 = testSchemaHelper.createFreshSchema();
            String schema3 = testSchemaHelper.createFreshSchema();

            assertNotEquals(schema1, schema2);
            assertNotEquals(schema2, schema3);
            assertNotEquals(schema1, schema3);

            testSchemaHelper.dropSchema(schema1);
            testSchemaHelper.dropSchema(schema2);
            testSchemaHelper.dropSchema(schema3);
        }
    }

    @Nested
    @DisplayName("Public schema access")
    class PublicSchemaTests {

        @Test
        @DisplayName("plans table is visible from both tenant schemas")
        void publicSchema_plansTable_isVisibleFromBothTenants() {
            useTenant(TENANT_A, schemaA);
            var freePlan = testDataBuilder.getFreePlan();
            var proPlan = testDataBuilder.getProPlan();
            var enterprisePlan = testDataBuilder.getEnterprisePlan();

            assertEquals("FREE", freePlan.getCode());
            assertEquals("PRO", proPlan.getCode());
            assertEquals("ENTERPRISE", enterprisePlan.getCode());

            useTenant(TENANT_B, schemaB);
            assertEquals(freePlan.getId(), testDataBuilder.getFreePlan().getId());
            assertEquals(proPlan.getId(), testDataBuilder.getProPlan().getId());
        }
    }

    @Nested
    @DisplayName("Cross-schema data safety")
    class CrossSchemaSafetyTests {

        @Test
        @DisplayName("updating tenant B data does not affect tenant A")
        void updatingTenantB_doesNotAffectTenantA() {
            useTenant(TENANT_A, schemaA);
            Subscription subA = testDataBuilder.subscription()
                    .plan(testDataBuilder.getFreePlan())
                    .build();

            useTenant(TENANT_B, schemaB);
            Subscription subB = testDataBuilder.subscription()
                    .plan(testDataBuilder.getProPlan())
                    .build();
            subB.setStatus(SubscriptionStatus.CANCELLED);
            subscriptionRepository.save(subB);

            useTenant(TENANT_A, schemaA);
            Subscription reloadedA = subscriptionRepository.findById(subA.getId()).orElseThrow();
            assertEquals(SubscriptionStatus.ACTIVE, reloadedA.getStatus());
            assertEquals(testDataBuilder.getFreePlan().getId(), reloadedA.getPlanId());

            useTenant(TENANT_B, schemaB);
            Subscription reloadedB = subscriptionRepository.findById(subB.getId()).orElseThrow();
            assertEquals(SubscriptionStatus.CANCELLED, reloadedB.getStatus());
            assertEquals(testDataBuilder.getProPlan().getId(), reloadedB.getPlanId());
        }
    }
}
