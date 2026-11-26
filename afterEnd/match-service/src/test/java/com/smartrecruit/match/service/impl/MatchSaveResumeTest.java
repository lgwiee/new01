package com.smartrecruit.match.service.impl;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.feign.ResumeFeignClient;
import com.smartrecruit.match.feign.dto.ResumeDTO;
import com.smartrecruit.match.mapper.MatchRecordMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MatchSaveResumeTest {

    private final MatchRecordMapper records = mock(MatchRecordMapper.class);
    private final ResumeFeignClient resumes = mock(ResumeFeignClient.class);
    private final MatchServiceImpl service = spy(new MatchServiceImpl(null, records, resumes,
            null, null, null, null, null, null));

    @Test
    void twoResumesForOneJobProduceTwoDistinctMatches() {
        MatchRequest first = prepare(4L);
        MatchRequest second = prepare(5L);
        when(records.insert(any(MatchRecord.class))).thenAnswer(invocation -> {
            MatchRecord row = invocation.getArgument(0);
            row.setId(100 + row.getResumeId());
            return 1;
        });

        MatchResponse firstMatch = service.saveOrUpdateMatch(first);
        MatchResponse secondMatch = service.saveOrUpdateMatch(second);

        assertThat(firstMatch.getId()).isEqualTo(104L);
        assertThat(firstMatch.getResumeId()).isEqualTo(4L);
        assertThat(secondMatch.getId()).isEqualTo(105L);
        assertThat(secondMatch.getResumeId()).isEqualTo(5L);
        verify(records).selectByUserResumeAndJob(42L, 4L, 73L);
        verify(records).selectByUserResumeAndJob(42L, 5L, 73L);
        verify(records, never()).updateById(any(MatchRecord.class));
    }

    @Test
    void concurrentSaveReusesTheExactMatchWithoutClearingFavorites() {
        MatchRequest request = prepare(5L);
        MatchRecord existing = new MatchRecord();
        existing.setId(105L);
        existing.setResumeId(5L);
        existing.setIsFavorite(1);
        when(records.selectByUserResumeAndJob(42L, 5L, 73L)).thenReturn(null, existing);
        when(records.insert(any(MatchRecord.class))).thenThrow(new DuplicateKeyException("same matcher"));

        MatchResponse result = service.saveOrUpdateMatch(request);

        assertThat(result.getId()).isEqualTo(105L);
        assertThat(result.getIsFavorite()).isEqualTo(1);
        verify(records).updateScore(105L, BigDecimal.valueOf(84), "{}");
    }

    private MatchRequest prepare(Long resumeId) {
        MatchRequest request = new MatchRequest();
        request.setUserId(42L);
        request.setJobId(73L);
        request.setResumeId(resumeId);
        ResumeDTO resume = new ResumeDTO();
        resume.setId(resumeId);
        when(resumes.getResumeById(resumeId)).thenReturn(Result.success(resume));
        MatchResponse score = new MatchResponse();
        score.setMatchScore(BigDecimal.valueOf(84));
        score.setScoreDetail("{}");
        doReturn(score).when(service).calculateMatch(request, resume);
        return request;
    }
}
