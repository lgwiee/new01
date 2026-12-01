package com.smartrecruit.job.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartrecruit.common.job.SearchJobIngestBatch;
import com.smartrecruit.common.utils.JwtUtils;
import com.smartrecruit.job.dto.BossJobItem;
import com.smartrecruit.job.dto.IngestRequest;
import com.smartrecruit.job.dto.IngestResponse;
import com.smartrecruit.job.ingest.IngestGuard;
import com.smartrecruit.job.ingest.IngestGuardProperties;
import com.smartrecruit.job.service.JobIngestService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static com.smartrecruit.common.job.SearchJobIngestBatch.PATH;
import static com.smartrecruit.common.job.SearchJobIngestBatch.SIGNATURE_HEADER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class SearchJobIngestControllerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final JobIngestService importer = mock(JobIngestService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchJobIngestController(json, importer)).build();

    @BeforeAll
    static void initSignatureKey() {
        JwtUtils.init("apply-search-test-key-for-signing-fixtures", 1000L);
    }

    @Test
    void acceptsSignedChineseFieldsAndUsesRawImportWithCanonicalSource() throws Exception {
        byte[] body = batch("Java 后端实习");
        var response = new IngestResponse(1, 0, 1, 0, 0, 0);
        when(importer.ingest(any())).thenReturn(response);

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(SIGNATURE_HEADER, JwtUtils.signSearchJobIngest(body)))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.inserted").value(0))
                .andExpect(jsonPath("$.data.duplicated").value(1));

        var capture = ArgumentCaptor.forClass(IngestRequest.class);
        verify(importer).ingest(capture.capture());
        var request = capture.getValue();
        assertEquals("boss", request.getSource());
        assertNull(request.getQuery());
        var job = json.readValue(request.getRawText(), BossJobItem[].class)[0];
        assertEquals("Java 后端实习", job.getTitle());
        assertEquals("https://www.zhipin.com/job_detail/job12345.html", job.getSourceUrl());
        assertEquals("job12345", job.getJobId());
        assertEquals("opaque-posting-ref", job.getSecurityId());
        assertEquals("本科", job.getEducation());
        assertEquals("软件服务", job.getIndustry());
        assertEquals(List.of("带薪年假"), job.getWelfare());
        assertEquals(0, new IngestGuard(new IngestGuardProperties()).filter(List.of(job)).getRejected());
    }

    @Test
    void retainsSupportedNewZhilianLinkAndReportsGuardRejections() throws Exception {
        byte[] body = json.writeValueAsBytes(new SearchJobIngestBatch("zhilian", List.of(
                posting("Java 后端实习", "https://www.zhaopin.com/jobdetail/CC12345.html"),
                posting("平台不一致", "https://www.zhipin.com/job_detail/job12345.html"),
                posting("无有效链接", null))));
        when(importer.ingest(any())).thenAnswer(call -> {
            IngestRequest request = call.getArgument(0);
            var rows = json.readValue(request.getRawText(), BossJobItem[].class);
            assertEquals("CC12345", rows[0].getJobId());
            assertNull(rows[1].getSourceUrl());
            var validation = new IngestGuard(new IngestGuardProperties()).filter(List.of(rows));
            assertEquals(1, validation.getAccepted());
            var response = new IngestResponse(3, 1, 0, 0, 0, 0);
            response.setGuardRejected(validation.getRejected());
            return response;
        });

        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(SIGNATURE_HEADER, JwtUtils.signSearchJobIngest(body)))
                .andExpect(jsonPath("$.data.inserted").value(1))
                .andExpect(jsonPath("$.data.guardRejected").value(2));
    }

    @Test
    void rejectsUnsignedTamperedAndExpiredBodiesBeforeImport() throws Exception {
        byte[] body = batch("Java 后端实习");
        String signature = JwtUtils.signSearchJobIngest(body);
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(batch("篡改的职位"))
                        .header(SIGNATURE_HEADER, signature))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(SIGNATURE_HEADER, "0" + signature.substring(signature.indexOf('.'))))
                .andExpect(jsonPath("$.code").value(403));
        verifyNoInteractions(importer);
    }

    private byte[] batch(String title) throws Exception {
        return json.writeValueAsBytes(new SearchJobIngestBatch("zhipin",
                List.of(posting(title, "https://www.zhipin.com/job_detail/job12345.html"))));
    }

    private static SearchJobIngestBatch.Posting posting(String title, String url) {
        return new SearchJobIngestBatch.Posting(url, "opaque-posting-ref", title, "示例科技", "广州", "天河区", "3-5K",
                "经验不限", "本科", List.of("Java"), "岗位描述", "软件服务", "100-499人", "已上市", List.of("带薪年假"));
    }
}
