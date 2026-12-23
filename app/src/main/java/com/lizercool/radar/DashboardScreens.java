package com.lizercool.radar;

import android.graphics.Typeface;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.DateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** The volunteer status and acknowledged, device-local history in revision 02. */
final class DashboardScreens {
    private DashboardScreens() {}

    static void render(MainActivity a, int screen) {
        if (screen == 8 || screen == 9) history(a);
        else status(a);
    }

    enum Action { NONE, REFRESH, START, RESUME_BACKGROUND, PAUSE, SETTINGS }

    static final class Status {
        final String badge, tone, title, detail, button;
        final Action action;
        Status(String badge,String tone,String title,String detail,String button,Action action) {
            this.badge=badge; this.tone=tone; this.title=title; this.detail=detail;
            this.button=button; this.action=action;
        }
    }

    // An old "measuring" bit is NOT sufficient evidence that a worker is currently running.
    // Neither presence of a previous /me response nor an OS permission conveys local consent.
    static Status describe(String state,boolean deleting,boolean blocked,boolean auth,
                           boolean offline,boolean approved,boolean enabled,boolean bg,
                           boolean notificationOk,boolean noTransport,boolean quotaUsed) {
        if (deleting || "deleting".equals(state))
            return new Status("Отзыв","warning","Участие остановлено",
                "На телефоне замеры выключены. Удаление устройства на сервере ещё не подтверждено.",
                "Проверить удаление",Action.REFRESH);
        if ("delete_unconfirmed".equals(state))
            return new Status("Отзыв","warning","Привязка недоступна",
                "Токен больше не принимается. Локальные данные удалены; подтвердить удаление записи на сервере не удалось.",
                "",Action.NONE);
        if (auth || "auth".equals(state))
            return new Status("Требуется действие","warning","Токен недействителен",
                "Замеры остановлены. Обратись к администратору Radar перед новым подключением.",
                "Открыть настройки",Action.SETTINGS);
        if (blocked || "blocked".equals(state) || "server_denied".equals(state))
            return new Status("Нет допуска","warning","Участие ограничено",
                "Сервер не разрешает этому устройству выполнять замеры. Можно обновить статус или отозвать согласие в настройках.",
                "Обновить статус",Action.REFRESH);
        if (offline || "offline".equals(state))
            return new Status("Нет связи","warning","Сервер недоступен",
                "Не удалось связаться с Radar. Это ничего не говорит о доступности проверяемых сайтов.",
                "Повторить подключение",Action.REFRESH);
        if ("throttled".equals(state) || "unavailable".equals(state))
            return new Status("Ожидание","warning","Сервер просит подождать",
                "Следующая попытка возможна после паузы. Это ограничение Radar, а не результат проверки сайта.",
                "Обновить статус",Action.REFRESH);
        if ("local_error".equals(state) || "api_error".equals(state))
            return new Status("Ошибка","warning","Не удалось завершить запрос",
                "Проверка не подтверждена. Это не означает, что сайт недоступен.",
                "Обновить статус",Action.REFRESH);
        if (!approved)
            return new Status("На рассмотрении","warning","Ждём одобрения",
                "Заявка отправлена. Модератор должен одобрить устройство; до этого замеров нет.",
                "Обновить статус",Action.REFRESH);
        if (!enabled && bg)
            return new Status("Фон на паузе","neutral","Замеры на паузе",
                "Фон разрешён, но новых замеров не будет до твоего подтверждения.",
                "Возобновить фон",Action.RESUME_BACKGROUND);
        if (!enabled)
            return new Status("Готов к запуску","neutral","Замеры на паузе",
                "Узел одобрен. Запусти разовую проверку, когда тебе удобно. Фон включается отдельно в разделе «Режим».",
                "Начать замеры",Action.START);

        if (bg && !notificationOk)
            return new Status("Фон приостановлен","warning","Уведомления выключены",
                "Без видимого уведомления Radar не проводит фоновые замеры. Разрешение можно изменить в настройках Android.",
                "Поставить на паузу",Action.PAUSE);
        if (noTransport || "network_wait".equals(state))
            return new Status("Ожидание","neutral","Ждём подходящую сеть",
                "Для замера нужна сеть типа, указанного при регистрации и разрешённого в твоих условиях.",
                bg?"Поставить на паузу":"Повторить проверку",bg?Action.PAUSE:Action.START);
        if (quotaUsed)
            return new Status("Лимит","neutral","Лимит замеров исчерпан",
                "Новые замеры не начнутся, пока не освободится часть бюджета за последние 24 часа.",
                bg?"Поставить на паузу":"Обновить статус",bg?Action.PAUSE:Action.REFRESH);
        if ("battery_wait".equals(state))
            return new Status("Ожидание","neutral","Ждём подходящий заряд",
                "Заряд или подключение к питанию пока не соответствуют выбранным условиям.",
                bg?"Поставить на паузу":"Повторить проверку",bg?Action.PAUSE:Action.START);
        if (bg)
            return new Status("В фоне","positive","Замеры в фоне",
                "Фоновый режим включён. Android сам выбирает время запуска с учётом сети и заряда. Во время проверки доступна пауза из уведомления.",
                "Поставить на паузу",Action.PAUSE);
        return new Status("Без фонового режима","neutral",
            "idle".equals(state)?"Ожидание задания":"Разовая проверка",
            "Замеры запускаются вручную, пока приложение открыто. Пустая очередь не означает сбой сети.",
            "Запустить ещё раз",Action.START);
    }

    private static void status(MainActivity a) {
        RadarUi ui=a.ui(); SecureStore st=a.store(); VolunteerRunner.Snapshot s=a.snapshot();
        LinearLayout p=ui.page("МОЙ УЗЕЛ","Статус",0,a::tab);
        boolean paused=st.paused(), deleting=st.deletePending();
        boolean enabled=!paused && st.consent() && st.publicOptIn() && !deleting;
        boolean bg=st.background();
        boolean mobile="mobile".equals(st.netType());
        boolean permittedTransport=mobile?st.mobileAllowed():st.wifiAllowed();
        int daily=st.dailyMiB();
        long now=System.currentTimeMillis();
        boolean quotaUsed=s.approved && enabled &&
            (st.attempts24h(now)>=24 || st.usedBytes(now)+(512L<<10)>(daily*(1L<<20)));
        Status d=describe(s.state,deleting,s.blocked,s.authRequired,s.offline,s.approved,
            enabled,bg,!bg || RadarScheduler.notificationsAllowed(a),!permittedTransport,quotaUsed);

        LinearLayout summary=ui.card(p);
        summary.setMinimumHeight(ui.dp(205));
        ui.pill(summary,d.badge,d.tone);
        ui.gap(summary,20);
        ui.stateTitle(summary,d.title);
        ui.gap(summary,8);
        ui.body(summary,d.detail);

        ui.gap(p,26);
        ui.label(p,"ПАРАМЕТРЫ УЗЛА");
        ui.gap(p,9);
        LinearLayout facts=ui.card(p);
        if (deleting) {
            fact(ui,facts,"Участие","Остановлено",true);
            fact(ui,facts,"На сервере","Ждём подтверждения",false);
        } else if (s.offline || "offline".equals(s.state)) {
            fact(ui,facts,"Последняя связь",localTime(a,s.lastContactMs,true),true);
            fact(ui,facts,"Новых заданий","Не получено",true);
            fact(ui,facts,"Отправка результатов","Приостановлена",false);
        } else if (!s.approved || s.blocked || s.authRequired || "server_denied".equals(s.state)) {
            fact(ui,facts,"Подключение",s.authRequired?"Токен недействителен":"Настроено",true);
            fact(ui,facts,"Допуск к замерам",s.blocked || s.authRequired || "server_denied".equals(s.state)?"Нет":"Ожидает",true);
            fact(ui,facts,"Проверок выполнено",Long.toString(Math.max(0,s.completed)),false);
        } else {
            if (bg && enabled) fact(ui,facts,"Сегодня",Integer.toString(countToday(st.history(),now))+" подтверждено",true);
            else fact(ui,facts,"Фоновый режим",bg?"Разрешён":"Выключен",true);
            fact(ui,facts,"Сеть",permittedTransport?(mobile?"Мобильная":"Только Wi-Fi"):"Не разрешена",true);
            fact(ui,facts,"Лимит в день",daily+" МиБ",false);
        }
        if (st.pausePending() && paused && !deleting && !s.authRequired && !s.blocked) {
            ui.gap(p,9); ui.note(p,"Локальная пауза действует. Подтверждение от сервера ещё не получено.");
        }
        ui.gap(p,20);
        Runnable action=null;
        switch(d.action) {
            case REFRESH: action=a::refresh; break;
            case START: action=a::startForeground; break;
            case RESUME_BACKGROUND: action=()->a.show(7); break;
            case PAUSE: action=a::pauseMeasurements; break;
            case SETTINGS: action=()->a.tab(3); break;
            default: break;
        }
        if(action!=null) {
            Button b=ui.button(p,d.button,action);
            // Even when a network operation is pending, the user must be able to pause.
            b.setEnabled(d.action==Action.PAUSE || d.action==Action.SETTINGS || !a.busy());
        }
        if(enabled && d.action!=Action.PAUSE) {
            ui.gap(p,8); ui.secondary(p,"Поставить на паузу",a::pauseMeasurements);
        }
        if (!deleting && d.action!=Action.REFRESH && !s.authRequired && !s.blocked) {
            ui.gap(p,8); ui.secondary(p,"Обновить статус",a::refresh).setEnabled(!a.busy());
        }
    }

    private static void fact(RadarUi ui,LinearLayout parent,String label,String value,boolean more) {
        ui.row(parent,label,value); if(more) ui.divider(parent);
    }
    static int countToday(JSONArray records,long now) {
        Calendar t=Calendar.getInstance(); t.setTimeInMillis(now);
        t.set(Calendar.HOUR_OF_DAY,0); t.set(Calendar.MINUTE,0); t.set(Calendar.SECOND,0); t.set(Calendar.MILLISECOND,0);
        long from=t.getTimeInMillis(); int count=0;
        for(int i=0;i<records.length();i++) {
            JSONObject r=records.optJSONObject(i);
            if(r!=null && r.optLong("at_ms",-1)>=from && r.optLong("at_ms",-1)<=now) count++;
        }
        return count;
    }
    private static String localTime(MainActivity a,long ts,boolean withDay) {
        if(ts<=0) return "Ещё не было";
        Date date=new Date(ts);
        String clock=android.text.format.DateFormat.getTimeFormat(a).format(date);
        if(!withDay) return clock;
        Calendar now=Calendar.getInstance(), then=Calendar.getInstance(); then.setTimeInMillis(ts);
        if(now.get(Calendar.YEAR)==then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR)==then.get(Calendar.DAY_OF_YEAR)) return "Сегодня, "+clock;
        return DateFormat.getDateInstance(DateFormat.SHORT,Locale.getDefault()).format(date)+", "+clock;
    }
    private static void history(MainActivity a) {
        RadarUi ui=a.ui();
        LinearLayout p=ui.page("ЭТО УСТРОЙСТВО","История",2,a::tab);
        JSONArray records=a.store().history();
        ui.intro(p,records.length()==0 ? "Здесь будут только замеры этого телефона."
            : "Сохранённые на этом телефоне результаты, которые принял сервер Radar.");
        ui.gap(p,26); ui.label(p,"ЛОКАЛЬНЫЙ ЖУРНАЛ"); ui.gap(p,9);
        LinearLayout list=ui.card(p);
        if(records.length()==0) {
            TextView no=ui.text(list,"00",43,ui.accent,false);
            no.setTypeface(Typeface.MONOSPACE); no.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            ui.gap(list,12);
            ui.text(list,"Пока нет замеров",21,ui.ink,true);
            ui.gap(list,8); ui.body(list,"После первого принятого замера здесь появятся время, домен и результат.");
            ui.gap(p,20); ui.button(p,"К статусу узла",()->a.tab(0));
            return;
        }
        final int[] rendered={0};
        appendHistory(a,ui,list,records,rendered,15);
        if(rendered[0]<records.length()) {
            ui.gap(p,8);
            final Button[] more={null};
            more[0]=ui.secondary(p,"Показать ещё",()->{
                appendHistory(a,ui,list,records,rendered,15);
                if(rendered[0]>=records.length()) more[0].setVisibility(android.view.View.GONE);
            });
        }
        ui.gap(p,16); ui.note(p,"Неуспешный замер не доказывает блокировку РКН: возможны сбои сайта, сети или DNS.");
    }
    private static void appendHistory(MainActivity a,RadarUi ui,LinearLayout list,JSONArray arr,int[] cursor,int limit) {
        int end=Math.min(arr.length(),cursor[0]+limit);
        for(;cursor[0]<end;cursor[0]++) {
            JSONObject r=arr.optJSONObject(cursor[0]); if(r==null) continue;
            if(cursor[0]>0) { ui.gap(list,10); ui.divider(list); ui.gap(list,10); }
            String kind=r.optString("kind","");
            String time=localTime(a,r.optLong("at_ms",0),true);
            ui.label(list,time+"   /   "+kind.toUpperCase(Locale.ROOT));
            ui.text(list,r.optString("host",""),15,ui.ink,true);
            boolean ok=r.optBoolean("ok",false);
            long ms=r.optLong("latency_ms",-1);
            // Failed HTTP may still mean the server answered with 403/451/500. No causal inference.
            String outcome=ok?"Успешно":"Неуспешно";
            ui.text(list,outcome+(ms>=0?"   ·   "+ms+" мс":""),13,ok?ui.positive:ui.muted,false);
        }
    }
}
