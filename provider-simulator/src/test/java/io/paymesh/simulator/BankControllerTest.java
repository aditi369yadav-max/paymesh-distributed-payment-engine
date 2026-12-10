package io.paymesh.simulator;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class BankControllerTest {

    @Autowired MockMvc mvc;

    @Test
    void exposesTheProtocolCoreRelaysOn() throws Exception {
        mvc.perform(post("/providers/ALPHA/failure?mode=DOWN")).andExpect(status().isOk());
        mvc.perform(get("/providers/ALPHA/health")).andExpect(jsonPath("$.available").value(false));
        mvc.perform(post("/providers/ALPHA/charges").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reference\":\"r1\",\"amountMinor\":500,\"currency\":\"INR\"}"))
                .andExpect(jsonPath("$.state").value("REJECTED"));
        mvc.perform(get("/providers/ALPHA/charges/r1")).andExpect(jsonPath("$.state").value("NOT_FOUND"));
        mvc.perform(post("/providers/ALPHA/charges/r1/void")).andExpect(jsonPath("$.state").value("VOIDED"));
        mvc.perform(post("/reset")).andExpect(status().isOk());
        mvc.perform(get("/providers/NOPE/health")).andExpect(status().isNotFound());
    }
}
