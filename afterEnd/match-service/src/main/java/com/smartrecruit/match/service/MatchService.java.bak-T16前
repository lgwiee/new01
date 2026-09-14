package com.smartrecruit.match.service;

import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.entity.MatchRecord;

import java.util.List;

public interface MatchService {

    MatchResponse calculateMatch(MatchRequest request);

    MatchResponse saveOrUpdateMatch(MatchRequest request);

    List<MatchRecord> getUserMatches(Long userId);

    MatchRecord getMatchDetail(Long matchId);

    void toggleFavorite(Long matchId);

    void toggleIgnore(Long matchId);
}
