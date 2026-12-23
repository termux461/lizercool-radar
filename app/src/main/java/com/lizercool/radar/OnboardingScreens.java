package com.lizercool.radar;

import android.app.AlertDialog;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.nio.charset.StandardCharsets;

/** Approved v02: local disclosure followed by explicit invitation-based registration. */
final class OnboardingScreens {
    private OnboardingScreens() {}

    static void render(MainActivity a, int screen) {
        if (screen == 1) consent(a);
        else if (screen == 2) connect(a);
        else throw new IllegalArgumentException("Unknown onboarding screen");
    }

    private static void consent(MainActivity a) {
        RadarUi ui = a.ui();
        LinearLayout page = ui.page("УЧАСТИЕ / 01", "Стать добровольцем", -1, null);
        String transition=a.snapshot().state;
        if ("delete_unconfirmed".equals(transition) || "deleted".equals(transition)) {
            LinearLayout receipt=ui.card(page);
            ui.body(receipt, "deleted".equals(transition) ? "Устройство отключено. Сервер подтвердил удаление привязки."
                    : "Замеры остановлены, данные на телефоне удалены. Сервер не принял прежний токен: удаление записи не подтверждено.");
            ui.gap(page,12);
        }
        ui.intro(page, "Помоги проверить, открываются ли публичные сайты из твоей сети.");
        ui.gap(page, 24);
        LinearLayout terms = ui.card(page);
        ui.item(terms, "01", "Проверки публичных сайтов", "Участники сайта могут запрашивать проверку разных доменов. Устройство получит задания только для разрешённых сайтов.");
        ui.divider(terms);
        ui.item(terms, "02", "Без доступа к телефону", "GPS, контакты и личные ссылки не нужны.");
        ui.divider(terms);
        ui.item(terms, "03", "Только с твоего разрешения", "Фоновый режим включается отдельно. Замеры можно поставить на паузу.");
        ui.gap(page, 20);
        ui.body(page, "Сервер получит указанные тобой регион, оператора, тип сети и результат замера. Адрес соединения виден серверу и проверяемому сайту. Личные URL и команды не принимаются.");
        ui.gap(page, 22);
        CheckBox accept = ui.check(page, "Разрешаю передавать эти данные.", false, null);
        accept.setSaveEnabled(false);
        ui.gap(page, 12);
        Button next = ui.button(page, "Продолжить", () -> { if (accept.isChecked()) a.acceptConsent(); });
        next.setEnabled(false);
        accept.setOnCheckedChangeListener((v, yes) -> next.setEnabled(yes));
        ui.gap(page,8);ui.secondary(page,"Проверить обновления",a.updates()::manualCheck);
        ui.note(page,"После подключения Radar проверяет версию на GitHub при открытии в безлимитной сети. Это можно отключить в настройках.");

    }

    // Non-secret inputs survive orientation/night/split-screen recreation in memory only.
    static final class Draft {
        final String server, region, operator; final int type;
        Draft(String server,String region,String operator,int type) {
            this.server=server;this.region=region;this.operator=operator;this.type=type;
        }
    }
    static Draft draft(View root) {
        EditText server=root.findViewWithTag("enroll-server"), region=root.findViewWithTag("enroll-region"),
            operator=root.findViewWithTag("enroll-operator");
        View selection=root.findViewWithTag("enroll-network-mobile");
        if(server==null || region==null || operator==null)return null;
        String safeOrigin="";
        try {safeOrigin=RadarApi.normalizeOrigin(value(server));} catch(IllegalArgumentException ignore) {}
        return new Draft(safeOrigin,value(region),value(operator),selection==null?0:1);
    }

    private static void connect(MainActivity a) {
        final RadarUi ui = a.ui();
        final LinearLayout page = ui.page("УЧАСТИЕ / 02", "Подключить устройство", -1, null);
        ui.intro(page, "Нужен адрес Radar и одноразовое приглашение от администратора.");
        if(a.enrollmentReplyUnknown()) {
            ui.gap(page,8); ui.note(page,"Ответ на предыдущую заявку не получен. Уточни у администратора, было ли использовано приглашение.");
        }
        ui.gap(page, 24);
        EditText server = ui.input(page, "Сервер Radar", "https://radar.example", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field(server, 320);
        ui.gap(page, 16);
        EditText invite = ui.input(page, "Одноразовое приглашение", "Введи код из приглашения", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field(invite, 256);
        if (android.os.Build.VERSION.SDK_INT >= 30) invite.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        ui.gap(page, 16);
        EditText region = ui.input(page, "Регион", "Укажи вручную", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        field(region, 100);
        ui.gap(page, 16);
        EditText operator = ui.input(page, "Оператор", "Укажи своего провайдера", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        field(operator, 100);
        operator.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        ui.gap(page, 16);
        TextView networkLabel = ui.text(page, "Тип сети", 13, ui.ink, true);
        ui.gap(page, 7);
        String[] choices = {"Wi-Fi / фиксированная", "Мобильная сеть"};
        final int[] selected = {0};
        server.setTag("enroll-server");region.setTag("enroll-region");operator.setTag("enroll-operator");
        Draft draft=a.takeEnrollmentDraft();
        if (draft!=null) {
            server.setText(draft.server);region.setText(draft.region);operator.setText(draft.operator);
            selected[0]=draft.type==1?1:0;
        }
        Button net = ui.secondary(page, choices[selected[0]] + "  ▾", null);
        net.setTag(selected[0]==1?"enroll-network-mobile":"enroll-network-fixed");
        net.setId(View.generateViewId()); networkLabel.setLabelFor(net.getId());
        net.setContentDescription("Тип сети: " + choices[selected[0]] + ". Изменить");
        net.setOnClickListener(v -> new AlertDialog.Builder(ui.context)
                .setTitle("Тип сети измерений").setSingleChoiceItems(choices, selected[0], (d, i) -> {
                    selected[0] = i;net.setTag(i==1?"enroll-network-mobile":"enroll-network-fixed");
                    net.setText(choices[i] + "  ▾");
                    net.setContentDescription("Тип сети: " + choices[i] + ". Изменить"); d.dismiss();
                }).setNegativeButton("Отмена", null).show());
        ui.gap(page, 8);
        ui.note(page, "Выбери сеть, из которой будешь делать замеры. При выборе мобильной сети расход трафика нужно будет разрешить отдельно.");
        ui.gap(page, 16);
        final TextView help = ui.note(page, "");
        help.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.gap(page, 8);
        Button submit = ui.button(page, "Отправить заявку", null);
        final EditText[] inputs = {server,invite,region,operator};
        Runnable update = () -> {
            String s = value(server), i = value(invite), r = value(region), o = value(operator);
            String problem = firstProblem(s, i, r, o);
            submit.setEnabled(!a.busy() && problem == null);
            help.setText(a.busy() ? "Заявка отправляется…" : problem == null ? "" : problem);
        };
        for (EditText input : inputs) {
            input.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s,int st,int n,int after){}
                @Override public void onTextChanged(CharSequence s,int st,int before,int count){update.run();}
                @Override public void afterTextChanged(Editable s){}
            });
        }
        submit.setOnClickListener(v -> {
            if (a.busy()) return;
            String s=value(server), i=value(invite), r=value(region), o=value(operator);
            if (firstProblem(s,i,r,o) != null) { update.run(); return; }
            a.register(RadarApi.normalizeOrigin(s),i,r,o,selected[0] == 0 ? "fixed" : "mobile");
            update.run();
            // No automatic retry: only re-enable the existing form after the control request completes.
            if (a.busy()) submit.postDelayed(new Runnable() {
                @Override public void run() {
                    if (!submit.isAttachedToWindow()) return;
                    update.run();
                    if (a.busy()) submit.postDelayed(this, 350);
                }
            }, 350);
        });
        update.run();
        ui.gap(page,8);ui.secondary(page,"Проверить обновления",a.updates()::manualCheck);
        if (a.busy()) submit.postDelayed(new Runnable() {
            @Override public void run() {
                if (!submit.isAttachedToWindow()) return;
                update.run();
                if (a.busy()) submit.postDelayed(this, 350);
            }
        },350);
    }

    private static void field(EditText e, int n) {
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(n)});
        e.setImeOptions(EditorInfo.IME_ACTION_NEXT | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        e.setSaveEnabled(false);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    }
    private static String value(EditText e) { return e.getText().toString().trim(); }
    private static String firstProblem(String s,String i,String r,String o) {
        if (s.isEmpty() || i.isEmpty() || r.isEmpty() || o.isEmpty()) return "Заполни все поля, чтобы отправить заявку.";
        try { RadarApi.normalizeOrigin(s); } catch (IllegalArgumentException invalid) {
            return "Укажи HTTPS-адрес сервера без пути, логина или параметров.";
        }
        if (i.length()>256 || i.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c) || Character.getType(c)==Character.FORMAT))
            return "Вставь код приглашения без пробелов.";
        if (!labelValid(r)) return "Проверь регион: до 100 байт, без служебных символов.";
        if (!labelValid(o)) return "Проверь название оператора: до 100 байт, без служебных символов.";
        return null;
    }
    private static boolean labelValid(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length <= 100 && !s.codePoints().anyMatch(c -> Character.isISOControl(c) || c == 0xfffd || Character.getType(c)==Character.FORMAT || Character.getType(c)==Character.SURROGATE);
    }
}
