package com.renterp.domain.moveout.dto;

import java.util.List;

/**
 * Batch 38 (CR-22): what the move-out date picker shows. The next 4 cycle
 * ends (BS month ends), today, and the property's notice period, so the app
 * can show the notice shortfall and the path before sending.
 */
public record MoveOutOptionsResponse(String todayBs, List<String> cycleEnds, int noticeDays, String startedAtBs) {}
