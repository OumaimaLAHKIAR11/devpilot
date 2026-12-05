package ma.ensias.devpilot.knowledge.internal.web;

import ma.ensias.devpilot.config.SecurityConfig;
import ma.ensias.devpilot.knowledge.api.AnswerCitation;
import ma.ensias.devpilot.knowledge.internal.rag.RagAnswer;
import ma.ensias.devpilot.knowledge.internal.rag.RagAnswerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.security.test.context.support.WithMockUser;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@WebMvcTest(RagAskController.class)
@Import(SecurityConfig.class)
class RagAskControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    RagAnswerService answerService;

    @Test
    @WithMockUser
    void returnsBackendResolvedCitationsForAuthenticatedRequest()
            throws Exception {
        UUID answerId = UUID.randomUUID();
        UUID contextId = UUID.randomUUID();
        UUID chunkId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        when(answerService.answer(any())).thenReturn(new RagAnswer(
                answerId,
                contextId,
                "The source documents state this fact [S1].",
                List.of(new AnswerCitation(
                        "S1",
                        chunkId,
                        documentId,
                        "Guide",
                        "https://example.test/guide",
                        "JAVA",
                        "en"
                )),
                false,
                null,
                "configured-model",
                "grounded-rag-v1"
        ));

        mockMvc.perform(MockMvcRequestBuilders.post("/api/knowledge/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"question":"What is documented?",
                                 "technology":"JAVA","language":"en"}
                                """))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.jsonPath("$.answerId")
                        .value(answerId.toString()))
                .andExpect(MockMvcResultMatchers.jsonPath("$.answer")
                        .value("The source documents state this fact [S1]."))
                .andExpect(MockMvcResultMatchers.jsonPath("$.citations[0].chunkId")
                        .value(chunkId.toString()))
                .andExpect(MockMvcResultMatchers.jsonPath("$.citations[0].documentId")
                        .value(documentId.toString()))
                .andExpect(MockMvcResultMatchers.jsonPath("$.systemPrompt")
                        .doesNotExist())
                .andExpect(MockMvcResultMatchers.jsonPath("$.model")
                        .doesNotExist());

        verify(answerService).answer(any());
    }

    @Test
    void deniesUnauthenticatedRequest() throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/api/knowledge/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"question\"}"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void validatesQuestionLength() throws Exception {
        String question = "a".repeat(8001);
        mockMvc.perform(MockMvcRequestBuilders.post("/api/knowledge/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"" + question + "\"}"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
    }
}
