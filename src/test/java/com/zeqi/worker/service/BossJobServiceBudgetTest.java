package com.zeqi.worker.service;

import com.zeqi.application.scoring.entity.JobTrackEntity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BossJobServiceBudgetTest {

    @Test
    void scarceDetailBudgetsNeverSplitIntoUnusableOneClickShares() {
        var first = track(1L, 1);
        var second = track(2L, 4);
        assertEquals(Map.of(1L, 2, 2L, 0), BossJobService.allocateTrackDetailBudgets(List.of(first, second), 2));
        assertEquals(Map.of(1L, 0, 2L, 2), BossJobService.allocateTrackDetailBudgets(List.of(second, first), 2));
        assertEquals(Map.of(1L, 3, 2L, 2), BossJobService.allocateTrackDetailBudgets(List.of(first, second), 5));

        var weighted = BossJobService.allocateTrackDetailBudgets(List.of(first, second), 21);
        assertEquals(21, weighted.values().stream().mapToInt(Integer::intValue).sum());
        assertTrue(weighted.get(2L) > weighted.get(1L));
    }

    private static JobTrackEntity track(long id, int weight) {
        var track = new JobTrackEntity();
        track.setId(id);
        track.setQuotaWeight(weight);
        return track;
    }
}
