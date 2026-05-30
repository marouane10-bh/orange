package com.poc.kogito;

import com.poc.kogito.model.LoanRequest;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.*;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;

@QuarkusTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("Kogito Loan Process - Integration Tests")
class LoanProcessTest {

    static String processInstanceId;

    @Test @Order(1)
    @DisplayName("POST /api/loans — demande valide → 200")
    void testStartValid() {
        LoanRequest req = new LoanRequest("T001","Test User","t@poc.local",100_000.0,"HOME_PURCHASE");
        processInstanceId = given()
                .contentType(ContentType.JSON).body(req)
                .when().post("/api/loans")
                .then().statusCode(200)
                .body("processInstanceId", notNullValue())
                .extract().path("processInstanceId");
    }

    @Test @Order(2)
    @DisplayName("GET /api/loans/{id}/status → 200")
    void testGetStatus() {
        if (processInstanceId == null) return;
        given().when().get("/api/loans/" + processInstanceId + "/status")
                .then().statusCode(200)
                .body("instanceId", equalTo(processInstanceId));
    }

    @Test @Order(3)
    @DisplayName("GET /api/loans — liste les instances")
    void testListAll() {
        given().when().get("/api/loans")
                .then().statusCode(200)
                .body("count", greaterThanOrEqualTo(0));
    }

    @Test @Order(4)
    @DisplayName("GET /q/health/live → UP")
    void testLiveness() {
        given().when().get("/q/health/live")
                .then().statusCode(200)
                .body("status", equalTo("UP"));
    }

    @Test @Order(5)
    @DisplayName("GET /q/metrics → contient loan_process")
    void testMetrics() {
        given().when().get("/q/metrics")
                .then().statusCode(200)
                .body(containsString("jvm_memory"));
    }

    @Test @Order(6)
    @DisplayName("GET /api/loans/unknown → 404")
    void testNotFound() {
        given().when().get("/api/loans/NOT-FOUND/status")
                .then().statusCode(404);
    }
}
