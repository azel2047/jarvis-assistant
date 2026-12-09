package com.jarvis.ui.views;

import com.jarvis.core.JarvisCore;
import com.jarvis.intelligence.ICalendarAdapter;
import com.jarvis.intelligence.IntelligenceAdapters.NewsHeadline;
import com.jarvis.intelligence.IntelligenceAdapters.SearchSnippet;
import com.jarvis.model.Reminder;
import com.jarvis.ui.JarvisAsync;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * SCREEN 7 — INTELLIGENCE CENTER
 * Sourced & timestamped Web Search, Weather, News, World Timezones, Authorized Calendar (.ics),
 * Reminders, and Personal Notes. Never fabricates results when offline.
 */
public class IntelligenceCenterView extends BorderPane {

    private final JarvisCore core;
    private final Label weatherLabel;
    private final ListView<String> clocksList;
    private final ListView<String> newsList;
    private final TextArea searchOutputArea;
    private final ListView<Reminder> remindersList;
    private final ListView<String> calendarList;

    public IntelligenceCenterView(JarvisCore core) {
        this.core = core;
        setPadding(new Insets(18));

        Label header = new Label("INTELLIGENCE CENTER");
        header.getStyleClass().add("screen-title");
        Label sub = new Label("Replaceable external intelligence adapters with mandatory source & timestamp attribution");
        sub.getStyleClass().add("screen-subtitle");
        VBox topBox = new VBox(2, header, sub);
        BorderPane.setMargin(topBox, new Insets(0, 0, 12, 0));
        setTop(topBox);

        // Panel A: Weather & World Timezones
        TextField cityInput = new TextField(core.config().getString("jarvis.intelligence.defaultCity", "Jakarta"));
        Button btnWeather = new Button("Fetch Weather");
        btnWeather.setOnAction(e -> refreshWeather(cityInput.getText()));

        this.weatherLabel = new Label("Click 'Fetch Weather' for live Open-Meteo telemetry.");
        weatherLabel.setWrapText(true);

        this.clocksList = new ListView<>();
        clocksList.setPrefHeight(135);
        Button btnRefreshTime = new Button("Refresh World Clocks");
        btnRefreshTime.setOnAction(e -> refreshClocks());

        VBox weatherTimeCard = new VBox(8,
                new Label("WEATHER & WORLD TIMEZONES"),
                new HBox(8, cityInput, btnWeather),
                weatherLabel,
                clocksList,
                btnRefreshTime
        );
        weatherTimeCard.getStyleClass().add("surface-panel");

        // Panel B: Web & General Knowledge Search
        TextField searchInput = new TextField();
        searchInput.setPromptText("Search web or general knowledge (e.g., Java 21 virtual threads)...");
        HBox.setHgrow(searchInput, Priority.ALWAYS);
        Button btnSearch = new Button("Search");
        btnSearch.getStyleClass().add("primary-button");
        btnSearch.setOnAction(e -> runWebSearch(searchInput.getText()));
        searchInput.setOnAction(e -> runWebSearch(searchInput.getText()));

        this.searchOutputArea = new TextArea();
        searchOutputArea.setEditable(false);
        searchOutputArea.setWrapText(true);
        searchOutputArea.setPrefRowCount(8);

        // Panel C: RSS News Feed
        this.newsList = new ListView<>();
        newsList.setPrefHeight(165);
        Button btnNews = new Button("Refresh News Feed");
        btnNews.setOnAction(e -> refreshNews());

        VBox searchNewsCard = new VBox(8,
                new Label("WEB & KNOWLEDGE SEARCH"),
                new HBox(8, searchInput, btnSearch),
                searchOutputArea,
                new HBox(10, new Label("LIVE RSS NEWS HEADLINES"), btnNews),
                newsList
        );
        searchNewsCard.getStyleClass().add("surface-panel");

        // Panel D: Reminders & Authorized Calendar
        TextField remTitle = new TextField();
        remTitle.setPromptText("Reminder title...");
        Spinner<Integer> remHours = new Spinner<>(1, 720, 24);
        remHours.setPrefWidth(75);
        Button btnAddRem = new Button("+ Reminder (hrs)");
        btnAddRem.getStyleClass().add("primary-button");
        btnAddRem.setOnAction(e -> {
            if (!remTitle.getText().isBlank()) {
                core.intelligence().createReminder(
                        core.activeUserId(), remTitle.getText().trim(), "Intelligence Center",
                        OffsetDateTime.now().plusHours(remHours.getValue()), "NONE"
                );
                remTitle.clear();
                refreshReminders();
            }
        });

        this.remindersList = new ListView<>();
        remindersList.setPrefHeight(140);
        remindersList.setCellFactory(lv -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Reminder item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.title() + " • Due " + item.remindAt());
            }
        });

        Button btnDismissRem = new Button("Dismiss Selected Reminder");
        btnDismissRem.setOnAction(e -> {
            Reminder sel = remindersList.getSelectionModel().getSelectedItem();
            if (sel != null) {
                core.intelligence().dismissReminder(sel.id());
                refreshReminders();
            }
        });

        CheckBox calendarConsentCheck = new CheckBox("Grant Explicit Calendar Account Permission");
        TextField calendarSourceField = new TextField();
        calendarSourceField.setPromptText("Authorized .ics file path or private iCal URL");
        Button btnSyncCal = new Button("Load Calendar");
        btnSyncCal.setOnAction(e -> {
            if (core.intelligence().calendarProvider() instanceof ICalendarAdapter ical) {
                ical.configureCalendar(calendarConsentCheck.isSelected(), calendarSourceField.getText());
            }
            refreshCalendar();
        });
        this.calendarList = new ListView<>();
        calendarList.setPrefHeight(120);

        VBox remCalCard = new VBox(8,
                new Label("REMINDERS"),
                new HBox(6, remTitle, remHours, btnAddRem),
                remindersList,
                btnDismissRem,
                new Label("CALENDAR INTEGRATION (.ICS)"),
                calendarConsentCheck,
                new HBox(6, calendarSourceField, btnSyncCal),
                calendarList
        );
        remCalCard.getStyleClass().add("surface-panel");

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(14);
        grid.add(weatherTimeCard, 0, 0);
        grid.add(searchNewsCard, 1, 0);
        grid.add(remCalCard, 2, 0);
        GridPane.setHgrow(searchNewsCard, Priority.ALWAYS);
        weatherTimeCard.setPrefWidth(300);
        remCalCard.setPrefWidth(340);

        setCenter(grid);

        refreshClocks();
        refreshReminders();
        refreshCalendar();
    }

    private void refreshClocks() {
        Map<String, String> clocks = core.intelligence().getWorldClocks();
        List<String> lines = clocks.entrySet().stream().map(e -> e.getKey() + "  ->  " + e.getValue()).toList();
        clocksList.setItems(FXCollections.observableArrayList(lines));
    }

    private void refreshWeather(String city) {
        weatherLabel.setText("Querying weather provider...");
        JarvisAsync.run(
                () -> core.intelligence().getWeather(city),
                wx -> {
                    if (!wx.available()) {
                        weatherLabel.setText(wx.statusNote());
                    } else {
                        weatherLabel.setText(String.format(
                                "%s: %.1f°C • %s • Wind %.1f km/h\nSource: %s @ %s",
                                wx.locationName(), wx.temperatureCelsius(), wx.conditionDescription(),
                                wx.windSpeedKmh(), wx.sourceName(), wx.retrievedAt()
                        ));
                    }
                },
                err -> weatherLabel.setText("Weather error: " + err.getMessage())
        );
    }

    private void runWebSearch(String query) {
        if (query == null || query.isBlank()) {
            return;
        }
        searchOutputArea.setText("Searching external intelligence providers...");
        JarvisAsync.run(
                () -> core.intelligence().searchWeb(query),
                rep -> {
                    if (!rep.available()) {
                        searchOutputArea.setText(rep.statusNote());
                        return;
                    }
                    StringBuilder sb = new StringBuilder(rep.statusNote()).append("\n\n");
                    for (SearchSnippet s : rep.results()) {
                        sb.append("• ").append(s.title()).append("\n  ").append(s.summary())
                                .append("\n  Source: ").append(s.source()).append(" | ").append(s.url())
                                .append(" | Retrieved: ").append(s.retrievedAt()).append("\n\n");
                    }
                    searchOutputArea.setText(sb.toString());
                },
                err -> searchOutputArea.setText("Search failed: " + err.getMessage())
        );
    }

    private void refreshNews() {
        JarvisAsync.run(
                () -> core.intelligence().getLatestNews(12),
                rep -> {
                    if (!rep.available()) {
                        newsList.setItems(FXCollections.observableArrayList(List.of(rep.statusNote())));
                        return;
                    }
                    List<String> items = rep.headlines().stream()
                            .map((NewsHeadline h) -> "[" + h.sourceName() + "] " + h.title() + " (" + h.publishedAt() + ")")
                            .toList();
                    newsList.setItems(FXCollections.observableArrayList(items));
                },
                null
        );
    }

    private void refreshReminders() {
        JarvisAsync.run(
                () -> core.intelligence().listReminders(core.activeUserId()),
                list -> remindersList.setItems(FXCollections.observableArrayList(list)),
                null
        );
    }

    private void refreshCalendar() {
        JarvisAsync.run(
                () -> core.intelligence().getCalendarEvents(15),
                rep -> {
                    if (!rep.authorizedAndConfigured()) {
                        calendarList.setItems(FXCollections.observableArrayList(List.of(rep.statusNote())));
                    } else {
                        List<String> evs = rep.events().stream()
                                .map(ev -> ev.summary() + " (" + ev.startIso() + ")")
                                .toList();
                        calendarList.setItems(FXCollections.observableArrayList(
                                evs.isEmpty() ? List.of("No events in authorized .ics source") : evs
                        ));
                    }
                },
                null
        );
    }
}
