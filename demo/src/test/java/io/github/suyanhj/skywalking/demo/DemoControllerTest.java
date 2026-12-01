// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.demo;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class DemoControllerTest {
    @Autowired MockMvc mvc;

    @Test
    void eventModesComplete() throws Exception {
        for (String mode : new String[]{"sync", "async", "nested", "error", "empty"}) {
            mvc.perform(post("/demo/events/" + mode)).andExpect(status().isOk())
                .andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.callbacks.length()").value("empty".equals(mode) ? 0 : "nested".equals(mode) ? 3 : 2));
        }
    }

    @Test
    void transactionalCompletion() throws Exception {
        mvc.perform(post("/demo/events/transactional").param("commit", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.withoutTransaction").value(0))
            .andExpect(jsonPath("$.beforeCompletion").value(0))
            .andExpect(jsonPath("$.afterCompletion").value(1))
            .andExpect(jsonPath("$.callbacks.length()").value(3));
        mvc.perform(post("/demo/events/transactional").param("commit", "false"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.afterCompletion").value(0))
            .andExpect(jsonPath("$.callbacks.length()").value(2));
    }

    @Test
    void payloadConditionsAndAsync() throws Exception {
        for (String async : new String[]{"true", "false"}) {
            mvc.perform(post("/demo/events/payload").param("async", async).param("condition", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.callbacks.length()").value(1));
            mvc.perform(post("/demo/events/payload").param("async", async).param("condition", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true))
                .andExpect(jsonPath("$.callbacks.length()").value(0));
        }
    }

    @Test
    void repeatAndBounds() throws Exception {
        mvc.perform(post("/demo/spans/repeat").param("count", "600").param("error", "true"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.callsExecuted").value(600));
        mvc.perform(post("/demo/spans/repeat").param("count", "2001"))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/demo/threadpool/status")).andExpect(status().isOk());
        mvc.perform(post("/demo/threadpool/load").param("tasks", "0"))
            .andExpect(status().isBadRequest());
    }
}
