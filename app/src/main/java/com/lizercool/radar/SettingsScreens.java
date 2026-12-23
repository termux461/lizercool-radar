package com.lizercool.radar;

import android.app.AlertDialog;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.Switch;

import java.net.URI;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Volunteer-owned controls from the approved v02 screens. No target list or remote control UI. */
public final class SettingsScreens {
    private SettingsScreens() {}

    public static void render(MainActivity a, int screen) {
        switch(screen) {
            case 6: limits(a); return;
            case 7: background(a); return;
            case 10: settings(a); return;
            case 11: revoke(a); return;
            default: throw new IllegalArgumentException("Unknown settings screen");
        }
    }

    private static void limits(MainActivity a) {
        RadarUi u=a.ui(); SecureStore s=a.store();
        LinearLayout p=u.page("МОИ УСЛОВИЯ","Ограничения",1,a::tab);
        u.intro(p,"Решай, когда Radar может выполнять замеры и сколько трафика расходовать.");
        u.gap(p,24); u.label(p,"ПОДКЛЮЧЕНИЕ"); u.gap(p,9);
        LinearLayout c=u.card(p);
        boolean fixed="fixed".equals(s.netType());
        boolean mobile="mobile".equals(s.netType());
        Switch wifiSwitch=u.toggle(c,"Wi-Fi",fixed && s.wifiAllowed(),
                v->a.applyPolicy(v,false,s.chargingOnly(),s.minBattery(),s.dailyMiB()));
        wifiSwitch.setEnabled(fixed);
        u.divider(c);
        Switch mobileSwitch=u.toggle(c,"Мобильная сеть",mobile && s.mobileAllowed(),
                v->a.applyPolicy(false,v,s.chargingOnly(),s.minBattery(),s.dailyMiB()));
        mobileSwitch.setEnabled(mobile);
        u.divider(c);
        u.row(c,"Трафик в день",s.dailyMiB()+" МиБ  ›",()->{
            int[] budgets={1,5,10,20,50,100};
            chooseNumber(a, "Лимит за последние 24 часа", budgets, s.dailyMiB()," МиБ",
                n->a.applyPolicy(fixed && s.wifiAllowed(),mobile && s.mobileAllowed(),s.chargingOnly(),s.minBattery(),n));
        });
        u.gap(p,9);
        u.note(p,"Узел зарегистрирован для "+(mobile?"мобильной сети":"Wi-Fi / фиксированной сети")+
                ". Для другого типа сети потребуется повторное подключение по приглашению.");
        u.gap(p,22);u.label(p,"БАТАРЕЯ И ФОН");u.gap(p,9);
        LinearLayout battery=u.card(p);
        u.toggle(battery,"Только при зарядке",s.chargingOnly(),
                v->a.applyPolicy(fixed && s.wifiAllowed(),mobile && s.mobileAllowed(),v,s.minBattery(),s.dailyMiB()));
        u.divider(battery);
        u.row(battery,"Минимум заряда",s.minBattery()+"%  ›",()->{
            int[] levels={10,20,30,40,50,75};
            chooseNumber(a,"Не начинать замеры ниже",levels,s.minBattery(),"%",
                n->a.applyPolicy(fixed && s.wifiAllowed(),mobile && s.mobileAllowed(),s.chargingOnly(),n,s.dailyMiB()));
        });
        u.divider(battery);
        u.row(battery,"Фоновый режим",s.background()?"Вкл.  ›":"Выкл.  ›",()->a.show(7));
        u.gap(p,16);
        long bytes=s.usedBytes(System.currentTimeMillis());
        u.note(p,"За последние 24 часа зарезервировано "+mib(bytes)+" из "+s.dailyMiB()+
                " МиБ. Это оценка для замеров, не счётчик оператора: служебные запросы и сетевые накладные расходы не включены.");
        u.gap(p,9);
        u.note(p,"При достижении лимита или смене сети новые замеры не начнутся. Списки сайтов вручную вести не нужно.");
    }

    private static String mib(long bytes) {
        if(bytes<=0) return "0";
        return String.format(Locale.forLanguageTag("ru"),"%.1f",bytes/(1024d*1024d));
    }

    private static AlertDialog.Builder dialog(MainActivity a) {
        int theme=a.ui().dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert;
        return new AlertDialog.Builder(a,theme);
    }

    private static void chooseNumber(MainActivity a,String title,int[] numbers,int current,String units,IntConsumer changed) {
        String[] labels=new String[numbers.length]; int index=-1;
        for(int i=0;i<labels.length;i++){labels[i]=numbers[i]+units;if(numbers[i]==current)index=i;}
        dialog(a).setTitle(title).setSingleChoiceItems(labels,index,(d,i)->{
            d.dismiss(); if(i>=0 && i<numbers.length && numbers[i]!=current) changed.accept(numbers[i]);
        }).setNegativeButton("Отмена",null).show();
    }

    private static void background(MainActivity a) {
        RadarUi u=a.ui(); SecureStore s=a.store();
        LinearLayout p=u.page("МОИ УСЛОВИЯ","Работа в фоне",-1,null);
        boolean enabled=s.background(), paused=s.paused();
        u.intro(p,enabled && paused?"Фон разрешён, но замеры на паузе. Возобнови их, только если хочешь снова участвовать.":enabled?"Фон разрешён на этом телефоне. Android сам выбирает время запуска.":
                "Radar сможет делать замеры, когда приложение свёрнуто. По умолчанию этот режим выключен.");
        u.gap(p,23);u.label(p,"ПРИМЕР УВЕДОМЛЕНИЯ");u.gap(p,9);
        LinearLayout preview=u.card(p);
        u.label(preview,"LizerCool Radar · пример");u.gap(preview,6);
        u.text(preview,"Идёт фоновая проверка",15,u.ink,true);u.gap(preview,7);
        u.text(preview,"Пауза",13,u.accent,true);
        u.gap(p,22);u.label(p,"ЧТО ИЗМЕНИТСЯ");u.gap(p,9);
        LinearLayout detail=u.card(p);
        u.body(detail,"Уведомление показывает, когда идёт проверка. Кнопка «Пауза» остановит её. Ограничения сети, батареи и трафика останутся в силе.");
        u.gap(detail,9);u.body(detail,"Если Android не даст приложению время или уведомления отключены, замера не будет. Точное расписание не гарантируется.");
        if(!enabled || paused) {
            u.gap(p,22);
            CheckBox consent=u.check(p,"Разрешаю замеры публичных сайтов в фоне при моих условиях.",false,null);
            u.gap(p,14);
            Button ok=u.button(p,enabled?"Возобновить фон":"Включить фоновый режим",a::confirmBackground);
            // Notification permission is requested by the controller only after this explicit action.
            ok.setEnabled(false);
            consent.setOnCheckedChangeListener((v,on)->ok.setEnabled(on && !a.busy()));
        }
        if(enabled) { u.gap(p,12);u.secondary(p,"Выключить фоновый режим",a::disableBackground); }
        u.gap(p,8);u.secondary(p,"К ограничениям",()->a.show(6));
    }

    private static void settings(MainActivity a) {
        RadarUi u=a.ui(); SecureStore s=a.store();
        LinearLayout p=u.page("МОЁ УЧАСТИЕ","Настройки",3,a::tab);
        u.label(p,"УСТРОЙСТВО");u.gap(p,9);
        LinearLayout c=u.card(p);
        String mode=a.themeMode();
        String[] keys={"system","light","dark"}, titles={"Системная","Светлая","Тёмная"};
        int current="dark".equals(mode)?2:"light".equals(mode)?1:0;
        u.row(c,"Тема",titles[current]+"  ›",()->dialog(a).setTitle("Тема приложения")
                .setSingleChoiceItems(titles,current,(d,i)->{d.dismiss();if(i>=0 && i<keys.length)a.setTheme(keys[i]);})
                .setNegativeButton("Отмена",null).show());
        u.divider(c);u.row(c,"Сервер",safeServer(s.origin()));
        u.divider(c);u.row(c,"Тип сети","mobile".equals(s.netType())?"Мобильная":"Wi-Fi / фиксированная");
        u.divider(c);u.row(c,"Обновления","Проверить  ›",a.updates()::manualCheck);
        u.divider(c);u.toggle(c,"Искать обновления при открытии",a.updates().autoEnabled(),a.updates()::setAutoEnabled);
        u.gap(p,8);u.note(p,"Безлимитная сеть, не чаще раза в сутки. GitHub видит IP; APK скачивается только по твоей команде.");
        u.gap(p,26);u.label(p,"КОНФИДЕНЦИАЛЬНОСТЬ");u.gap(p,9);
        LinearLayout privacy=u.card(p);
        u.text(privacy,"Какие данные уходят?",15,u.ink,true);u.gap(privacy,8);
        u.body(privacy,"Выбранные регион, оператор и тип сети, проверяемый домен, время и исход замера. Без GPS, личных подписок и истории посещений.");
        u.gap(privacy,9);
        u.note(privacy,"Адрес соединения виден серверу Radar и проверяемому сайту.");
        u.gap(p,20);u.danger(p,"Отозвать согласие",()->a.show(11));
    }

    private static String safeServer(String origin) {
        if(origin==null || origin.isEmpty()) return "Не настроен";
        try {
            URI uri=URI.create(origin);
            if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo()!=null || uri.getHost()==null) return "Некорректный адрес";
            return uri.getHost()+(uri.getPort()<0?"":":"+uri.getPort());
        } catch(IllegalArgumentException e) { return "Некорректный адрес"; }
    }

    private static void revoke(MainActivity a) {
        RadarUi u=a.ui(); SecureStore s=a.store();
        LinearLayout p=u.page("КОНФИДЕНЦИАЛЬНОСТЬ","Отозвать согласие?",-1,null);
        if(s.deletePending()){
            u.intro(p,"На этом телефоне замеры остановлены. Удаление привязки на сервере пока не подтверждено.");
            u.gap(p,20);
            u.secondary(p,"Проверить состояние",a::refresh);
            u.gap(p,8);u.secondary(p,"К статусу",()->a.tab(0));
            return;
        }
        u.intro(p,"Это действие отключит этот телефон от Radar.");
        u.gap(p,26);
        LinearLayout changes=u.card(p);
        u.item(changes,"01","Замеры остановятся сразу.",null);
        u.divider(changes);
        u.item(changes,"02","Привязка устройства будет удалена на сервере после подтверждения.",null);
        u.divider(changes);
        u.item(changes,"03","Для нового подключения понадобится новое приглашение.",null);
        u.gap(p,15);u.note(p,"Это не удалит уже опубликованную обезличенную статистику.");
        u.gap(p,26);u.secondary(p,"Оставить устройство",a::back);
        u.gap(p,10);u.danger(p,"Отозвать и отключить",a::revoke);
    }
}
