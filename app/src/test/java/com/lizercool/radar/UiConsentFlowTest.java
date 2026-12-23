package com.lizercool.radar;
import org.junit.Test;
import static org.junit.Assert.*;

/** Pure state checks for resume semantics; selecting the CTA only navigates to screen 07. */
public class UiConsentFlowTest {
    @Test public void pausedBackgroundOffersReviewedResumeInsteadOfForeground() {
        DashboardScreens.Status s=DashboardScreens.describe("active",false,false,false,false,true,false,true,true,false,false);
        assertEquals(DashboardScreens.Action.RESUME_BACKGROUND,s.action);
        assertEquals("Возобновить фон",s.button);
    }
    @Test public void initiallyPausedWithoutBackgroundOffersManualMeasurement() {
        DashboardScreens.Status s=DashboardScreens.describe("ready",false,false,false,false,true,false,false,true,false,false);
        assertEquals(DashboardScreens.Action.START,s.action);
    }
    @Test public void blockedPausedNodeCannotResumeViaMainCta() {
        DashboardScreens.Status s=DashboardScreens.describe("blocked",false,true,false,false,true,false,true,true,false,false);
        assertEquals(DashboardScreens.Action.REFRESH,s.action);
    }
    @Test public void unapprovedPausedNodeCannotResumeViaMainCta() {
        DashboardScreens.Status s=DashboardScreens.describe("waiting",false,false,false,false,false,false,true,true,false,false);
        assertEquals(DashboardScreens.Action.REFRESH,s.action);
    }
}
