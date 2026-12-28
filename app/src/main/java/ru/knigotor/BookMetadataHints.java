package ru.knigotor;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.SeriesOrder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Collections;
import java.util.List;

final class BookMetadataHints {
    private static final String FANTLAB = "https://fantlab.ru/work";
    private static final List<String> TOLKIEN = Arrays.asList(
            "Дж. Р. Р. Толкин", "Джон Рональд Руэл Толкин", "Джон Рональд Руэль Толкин",
            "Джон Рональд Руэл Толкиен", "J. R. R. Tolkien", "John Ronald Reuel Tolkien");
    // Individual works listed under the FantLab entry for The Lord of the Rings (work1693).
    private static final List<BookMetadataHints> TOLKIEN_VOLUMES = Arrays.asList(
            tolkien(1667, "Братство Кольца", "The Fellowship of the Ring", "Хранители", "Хранители Кольца",
                    "Дружество кольца", "Содружество кольца", "Товарищество кольца"),
            tolkien(1668, "Две твердыни", "The Two Towers", "Две башни", "Две крепости"),
            tolkien(1669, "Возвращение Короля", "The Return of the King", "Возвращение Государя"));
    private static final BookMetadataHints NONE =
            new BookMetadataHints(Collections.emptyList(), Collections.emptyList(), "");

    final List<String> titles;
    final List<String> authors;
    final String fantlabUrl;

    private BookMetadataHints(List<String> titles, List<String> authors, String fantlabUrl) {
        this.titles = titles;
        this.authors = authors;
        this.fantlabUrl = fantlabUrl;
    }

    private static final Pattern TRANSLATED = Pattern.compile("^(.+?)\\s*\\[([^\\[\\]]+)\\s+-\\s+[a-z]{2,3}\\]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PATRONYMIC = Pattern.compile("(?iu)^([а-яё-]+) ([а-яё-]+) [а-яё-]+(?:ович|евич|овна|евна)$");
    // Edition titles used for artwork only, never for merging books or choosing a download.
    private static final String[][] POTTER = {
            {"Гары Потэр і філасофскі камень", "Гарри Поттер и философский камень", "Harry Potter and the Philosopher's Stone"},
            {"Гары Потэр і таемны пакой", "Гарри Поттер и Тайная комната", "Harry Potter and the Chamber of Secrets"},
            {"Гары Потэр і вязень Азкабана", "Гарри Поттер и узник Азкабана", "Harry Potter and the Prisoner of Azkaban"},
            {"Гары Потэр і келіх агню", "Гарри Поттер и Кубок огня", "Harry Potter and the Goblet of Fire"},
            {"Гары Потэр і Ордэн Фенікса", "Гарри Поттер и Орден Феникса", "Harry Potter and the Order of the Phoenix"},
            {"Гары Потэр і Прынц-паўкроўка", "Гарри Поттер и Принц-полукровка", "Harry Potter and the Half-Blood Prince"},
            {"Гары Потэр і Дары Смерці", "Гарри Поттер и Дары Смерти", "Harry Potter and the Deathly Hallows"}
    };

    static BookMetadataHints forCover(Inpx.Book book, String isbn) {
        BookMetadataHints known = forBook(book, isbn);
        if (!known.fantlabUrl.isEmpty() || !known.authors.isEmpty() || WorkIdentity.of("", book).collection) return known;
        List<String> titles = new ArrayList<>(known.titles);
        List<String> authors = new ArrayList<>();
        Matcher translated = TRANSLATED.matcher(book.title);
        if (translated.matches()) {
            titles.add(translated.group(1).trim());
            titles.add(translated.group(2).trim());
        }
        Matcher name = PATRONYMIC.matcher(book.author);
        if (name.matches()) authors.add(name.group(2) + " " + name.group(1));
        String author = CatalogDb.normalize(book.author);
        if (author.equals("рид майн") || author.equals("майн рид")) authors.add("Mayne Reid");
        if (author.equals("лао шэ") || author.equals("лао ше")) authors.add("Lao She");
        if (author.equals("роулинг джоан") || author.equals("джоан роулинг") || author.equals("j k rowling")) {
            for (String[] aliases : POTTER) {
                if (Arrays.stream(aliases).noneMatch(book.title::equalsIgnoreCase)) continue;
                titles.addAll(Arrays.asList(aliases));
                authors.add("J. K. Rowling");
                authors.add("Дж. К. Роулинг");
                break;
            }
        }
        return new BookMetadataHints(titles, authors, "");
    }

    static BookMetadataHints forBook(Inpx.Book book, String isbn) {
        List<String> titles = SeriesOrder.onlineTitleAliases(book, isbn);
        if (!titles.isEmpty()) {
            return new BookMetadataHints(titles, SeriesOrder.authorAliases(book), SeriesOrder.fantlabWorkUrl(book, isbn));
        }
        WorkIdentity identity = WorkIdentity.of("", book);
        if (identity.collection) return NONE;
        if (book.authors.size() == 1) {
            for (BookMetadataHints volume : TOLKIEN_VOLUMES) {
                if (volume.titles.stream().noneMatch(alias -> identity.titleKey.equals(CatalogDb.normalize(alias)))) {
                    continue;
                }
                for (String author : volume.authors) {
                    if (MetadataNames.sameAuthors(book.authors, Collections.singletonList(author))) return volume;
                }
            }
        }
        return identity.title.equals(book.title) ? NONE
                : new BookMetadataHints(Collections.singletonList(identity.title), Collections.emptyList(), "");
    }

    private static BookMetadataHints tolkien(int id, String... titles) {
        return new BookMetadataHints(Arrays.asList(titles), TOLKIEN, FANTLAB + id);
    }
}
