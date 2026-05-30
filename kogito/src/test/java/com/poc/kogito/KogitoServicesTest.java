package com.poc.kogito;

import com.poc.kogito.model.LoanRequest;
import com.poc.kogito.service.CreditDecisionService;
import com.poc.kogito.service.ValidateApplicationService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
@DisplayName("Kogito Services Unit Tests")
class KogitoServicesTest {

    @Inject ValidateApplicationService validateService;
    @Inject CreditDecisionService creditDecisionService;

    @Test @DisplayName("Validation: demande complète → valide")
    void testValidOk() {
        var req = new LoanRequest("A001","Ahmed","a@poc.local",100_000.0,"HOME");
        var r = validateService.validate(req, "p-001");
        assertThat(r).containsEntry("applicationValid", true);
    }

    @Test @DisplayName("Validation: applicantId null → invalide")
    void testNullId() {
        var req = new LoanRequest(null,"Test","t@poc.local",50_000.0,"HOME");
        var r = validateService.validate(req, "p-002");
        assertThat(r).containsEntry("applicationValid", false)
                     .containsEntry("rejectionReason",  "MISSING_APPLICANT_ID");
    }

    @Test @DisplayName("Validation: email invalide → invalide")
    void testBadEmail() {
        var req = new LoanRequest("A002","Test","not-email",50_000.0,"HOME");
        var r = validateService.validate(req, "p-003");
        assertThat(r).containsEntry("applicationValid", false)
                     .containsEntry("rejectionReason",  "INVALID_EMAIL");
    }

    @ParameterizedTest(name = "score={0} amount={1} purpose={2} → {3}")
    @CsvSource({
        "750, 150000, HOME_PURCHASE,  APPROVED",
        "650,  80000, HOME_PURCHASE,  APPROVED",
        "580, 200000, PERSONAL,       MANUAL_REVIEW",
        "450,  50000, PERSONAL,       REJECTED",
        "600, 120000, HOME_RENOVATION,APPROVED"
    })
    @DisplayName("DMN: règles de décision paramétrées")
    void testDMN(int score, double amount, String purpose, String expected) {
        var req = new LoanRequest("DMN-T","DMN","dmn@poc.local", amount, purpose);
        var r = creditDecisionService.evaluateEligibility(req, score);
        assertThat(r.get("loanEligibility").toString()).isEqualTo(expected);
    }
}
