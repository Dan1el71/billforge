package com.billforge.business;

import com.billforge.app.BillforgeApplication;
import com.billforge.business.customer.entity.Customer;
import com.billforge.business.customer.repository.CustomerRepository;
import com.billforge.business.invoice.dto.AddLineItemRequest;
import com.billforge.business.invoice.entity.BusinessInvoice;
import com.billforge.business.invoice.entity.BusinessInvoiceItem;
import com.billforge.business.invoice.repository.BusinessInvoiceItemRepository;
import com.billforge.business.invoice.repository.BusinessInvoiceRepository;
import com.billforge.business.invoice.service.BusinessInvoiceService;
import com.billforge.shared.enums.billing.InvoiceStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.TestSchemaHelper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = BillforgeApplication.class)
@ActiveProfiles("test")
@DisplayName("BusinessInvoiceService Integration Tests")
class BusinessInvoiceServiceTest {

    @Autowired
    private BusinessInvoiceService businessInvoiceService;

    @Autowired
    private BusinessInvoiceRepository businessInvoiceRepository;

    @Autowired
    private BusinessInvoiceItemRepository businessInvoiceItemRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private TestSchemaHelper testSchemaHelper;

    private String currentSchema;

    @BeforeEach
    void setUp() {
        currentSchema = testSchemaHelper.createFreshSchema();
        TenantContext.setTenantId(1L);
        TenantContext.setCurrentSchema(currentSchema);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        testSchemaHelper.dropSchema(currentSchema);
    }

    /**
     * The service resolves the customer for every response, so the fixture
     * must exist in the tenant schema. The previous tests used customerId=1L
     * without creating it and only passed because they were disabled.
     */
    private Customer createCustomer() {
        return customerRepository.save(Customer.builder()
                .name("Test Customer")
                .email("customer@test.com")
                .build());
    }

    @Nested
    @DisplayName("addLineItem")
    class AddLineItemTests {

        @Test
        @DisplayName("addLineItem to draft invoice recalculates totals")
        void addLineItem_toDraftInvoice_recalculatesTotals() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-001")
                .status(InvoiceStatus.DRAFT)
                .subtotal(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(BigDecimal.ZERO)
                .customerId(customer.getId())
                .build());

            AddLineItemRequest request = AddLineItemRequest.builder()
                .description("Test Item")
                .quantity(new BigDecimal("2"))
                .unitPrice(new BigDecimal("100"))
                .build();

            var response = businessInvoiceService.addLineItem(invoice.getId(), request);

            assertNotNull(response);
            assertNotNull(response.getTotalAmount());
            assertTrue(response.getTotalAmount().compareTo(BigDecimal.ZERO) > 0);
        }

        @Test
        @DisplayName("addLineItem to open invoice throws ResourceException")
        void addLineItem_toOpenInvoice_throwsResourceException() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-002")
                .status(InvoiceStatus.OPEN)
                .subtotal(BigDecimal.ZERO)
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(BigDecimal.ZERO)
                .customerId(customer.getId())
                .build());

            AddLineItemRequest request = AddLineItemRequest.builder()
                .description("Test Item")
                .quantity(BigDecimal.ONE)
                .unitPrice(new BigDecimal("100"))
                .build();

            assertThrows(com.billforge.shared.exception.ResourceException.class, () ->
                businessInvoiceService.addLineItem(invoice.getId(), request)
            );
        }
    }

    @Nested
    @DisplayName("removeLineItem")
    class RemoveLineItemTests {

        @Test
        @DisplayName("removeLineItem recalculates total")
        void removeLineItem_recalculatesTotal() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-003")
                .status(InvoiceStatus.DRAFT)
                .subtotal(new BigDecimal("200"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("200"))
                .customerId(customer.getId())
                .build());

            BusinessInvoiceItem item = businessInvoiceItemRepository.save(BusinessInvoiceItem.builder()
                .invoice(invoice)
                .description("Test Item")
                .quantity(BigDecimal.ONE)
                .unitPrice(new BigDecimal("200"))
                .build());

            businessInvoiceService.removeLineItem(invoice.getId(), item.getId());

            BusinessInvoice updated = businessInvoiceRepository.findById(invoice.getId()).orElseThrow();
            assertEquals(0, updated.getTotalAmount().compareTo(BigDecimal.ZERO));
        }

        @Test
        @DisplayName("removeLineItem does not cause orphan removal exception")
        void removeLineItem_noOrphanRemovalException() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-004")
                .status(InvoiceStatus.DRAFT)
                .subtotal(new BigDecimal("100"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100"))
                .customerId(customer.getId())
                .build());

            BusinessInvoiceItem item = businessInvoiceItemRepository.save(BusinessInvoiceItem.builder()
                .invoice(invoice)
                .description("Test Item")
                .quantity(BigDecimal.ONE)
                .unitPrice(new BigDecimal("100"))
                .build());

            assertDoesNotThrow(() ->
                businessInvoiceService.removeLineItem(invoice.getId(), item.getId())
            );
        }
    }

    @Nested
    @DisplayName("voidInvoice")
    class VoidInvoiceTests {

        @Test
        @DisplayName("voidInvoice open succeeds")
        void voidInvoice_open_succeeds() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-008")
                .status(InvoiceStatus.OPEN)
                .subtotal(new BigDecimal("100"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100"))
                .customerId(customer.getId())
                .build());

            var response = businessInvoiceService.voidInvoice(invoice.getId());

            assertEquals(InvoiceStatus.VOID, response.getStatus());
        }

        @Test
        @DisplayName("voidInvoice paid invoice throws ResourceException")
        void voidInvoice_paidInvoice_throwsResourceException() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-009")
                .status(InvoiceStatus.PAID)
                .subtotal(new BigDecimal("100"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100"))
                .customerId(customer.getId())
                .build());

            assertThrows(com.billforge.shared.exception.ResourceException.class, () ->
                businessInvoiceService.voidInvoice(invoice.getId())
            );
        }
    }

    @Nested
    @DisplayName("getById")
    class GetByIdTests {

        @Test
        @DisplayName("getById returns invoice with items")
        void getById_returnsInvoiceWithItems() {
            Customer customer = createCustomer();
            BusinessInvoice invoice = businessInvoiceRepository.save(BusinessInvoice.builder()
                .invoiceNumber("BINV-010")
                .status(InvoiceStatus.DRAFT)
                .subtotal(new BigDecimal("100"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100"))
                .customerId(customer.getId())
                .build());

            businessInvoiceItemRepository.save(BusinessInvoiceItem.builder()
                .invoice(invoice)
                .description("Test Item")
                .quantity(BigDecimal.ONE)
                .unitPrice(new BigDecimal("100"))
                .build());

            var response = businessInvoiceService.getById(invoice.getId());

            assertNotNull(response);
            assertEquals("BINV-010", response.getInvoiceNumber());
            assertEquals(1, response.getItems().size());
        }
    }

    @Nested
    @DisplayName("list")
    class ListTests {

        @Test
        @DisplayName("list returns paged results")
        void list_returnsPagedResults() {
            Customer customer = createCustomer();
            for (int i = 0; i < 3; i++) {
                businessInvoiceRepository.save(BusinessInvoice.builder()
                    .invoiceNumber("BINV-LIST-" + i)
                    .status(InvoiceStatus.DRAFT)
                    .subtotal(BigDecimal.ZERO)
                    .taxAmount(BigDecimal.ZERO)
                    .totalAmount(BigDecimal.ZERO)
                    .customerId(customer.getId())
                    .build());
            }

            var page = businessInvoiceService.list(customer.getId(), InvoiceStatus.DRAFT, org.springframework.data.domain.PageRequest.of(0, 10));

            assertNotNull(page);
            assertTrue(page.getTotalElements() >= 3);
        }
    }
}
