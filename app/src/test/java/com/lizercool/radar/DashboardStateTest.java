package com.lizercool.radar;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.Calendar;
import static org.junit.Assert.*;

public final class DashboardStateTest {
    @Test public void deleteOverridesOtherSignals() {
        DashboardScreens.Status s=DashboardScreens.describe("active",true,true,true,true,true,true,true,true,false,false);
        assertEquals("Участие остановлено",s.title);
        assertEquals(DashboardScreens.Action.REFRESH,s.action);
    }
    @Test public void noApprovalNoStart() {
        assertEquals("Ждём одобрения",DashboardScreens.describe("active",false,false,false,false,false,true,true,true,false,false).title);
    }
    @Test public void localPauseOverridesLastMeasuringState() {
        assertEquals("Замеры на паузе",DashboardScreens.describe("measuring",false,false,false,false,true,false,true,true,false,false).title);
    }
    @Test public void backgroundNeedsPermissionAndDoesNotClaimRealMeasurement() {
        assertEquals("Уведомления выключены",DashboardScreens.describe("active",false,false,false,false,true,true,true,false,false,false).title);
        assertEquals("В фоне",DashboardScreens.describe("idle",false,false,false,false,true,true,true,true,false,false).badge);
        assertEquals("Без фонового режима",DashboardScreens.describe("measuring",false,false,false,false,true,true,false,true,false,false).badge);
    }
    @Test public void deniedNotAReachabilityResult() {
        assertEquals("Участие ограничено",DashboardScreens.describe("server_denied",false,false,false,false,true,false,false,true,false,false).title);
        assertEquals("Токен недействителен",DashboardScreens.describe("auth",false,false,true,false,true,false,false,true,false,false).title);
        assertEquals("Сервер недоступен",DashboardScreens.describe("offline",false,false,false,true,true,false,false,true,false,false).title);
    }
    @Test public void noNetworkOrBudgetPreventsActiveCaption() {
        assertEquals("Ждём подходящую сеть",DashboardScreens.describe("idle",false,false,false,false,true,true,true,true,true,false).title);
        assertEquals("Лимит замеров исчерпан",DashboardScreens.describe("idle",false,false,false,false,true,true,true,true,false,true).title);
    }
    @Test public void todayCountsOnlyRealLocalPastRecords() throws Exception {
        long now=System.currentTimeMillis(); Calendar c=Calendar.getInstance();
        c.setTimeInMillis(now);c.set(Calendar.HOUR_OF_DAY,0);c.set(Calendar.MINUTE,0);c.set(Calendar.SECOND,0);c.set(Calendar.MILLISECOND,0);
        JSONArray a=new JSONArray().put(new JSONObject().put("at_ms",c.getTimeInMillis()-1))
            .put(new JSONObject().put("at_ms",now)).put(new JSONObject().put("at_ms",now+1));
        assertEquals(1,DashboardScreens.countToday(a,now));
    }
}
