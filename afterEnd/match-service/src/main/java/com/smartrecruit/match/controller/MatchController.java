package com.smartrecruit.match.controller;

import com.smartrecruit.common.result.Result;
import com.smartrecruit.match.dto.MatchRequest;
import com.smartrecruit.match.dto.MatchResponse;
import com.smartrecruit.match.entity.MatchRecord;
import com.smartrecruit.match.service.MatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Slf4j
@RestController
@RequestMapping("/api/match")
@RequiredArgsConstructor
public class MatchController {

    private final MatchService matchService;

    @PostMapping("/calculate")
    public Result<MatchResponse> calculateMatch(@RequestBody MatchRequest request) {
        MatchResponse response = matchService.calculateMatch(request);
        return Result.success(response);
    }

    @PostMapping("/save")
    public Result<MatchResponse> saveMatch(@RequestBody MatchRequest request) {
        MatchResponse response = matchService.saveOrUpdateMatch(request);
        return Result.success(response);
    }

    @GetMapping("/user/{userId}")
    public Result<List<MatchRecord>> getUserMatches(@PathVariable Long userId) {
        List<MatchRecord> matches = matchService.getUserMatches(userId);
        return Result.success(matches);
    }

    @GetMapping("/{matchId}")
    public Result<MatchRecord> getMatchDetail(@PathVariable Long matchId) {
        MatchRecord match = matchService.getMatchDetail(matchId);
        return Result.success(match);
    }

    @PutMapping("/favorite/{matchId}")
    public Result<Void> toggleFavorite(@PathVariable Long matchId) {
        matchService.toggleFavorite(matchId);
        return Result.success(null);
    }

    @PutMapping("/ignore/{matchId}")
    public Result<Void> toggleIgnore(@PathVariable Long matchId) {
        matchService.toggleIgnore(matchId);
        return Result.success(null);
    }
}
