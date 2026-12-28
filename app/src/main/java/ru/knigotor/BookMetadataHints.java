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
        if (!known.fantlabUrl.isEmpty() || WorkIdentity.of("", book).collection) return known;
        List<String> titles = new ArrayList<>(known.titles);
        List<String> authors = new ArrayList<>(known.authors);
        Matcher translated = TRANSLATED.matcher(book.title);
        if (translated.matches()) {
            titles.add(translated.group(1).trim());
            titles.add(translated.group(2).trim());
        }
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
        String title = searchTitle(identity.title);
        String author = searchAuthor(book.author);
        if (CatalogDb.normalize(author).equals("михаил булгаков")) {
            // FantLab also lists the unfinished manuscript under the identical title.
            // Restrict the hint to the unqualified title. Both providers recheck the work.
            if (CatalogDb.normalize(identity.title).equals("мастер и маргарита")) {
                return new BookMetadataHints(Collections.singletonList(title),
                        Collections.singletonList(author), FANTLAB + 9164);
            }
            if (CatalogDb.normalize(title).equals("собачье сердце")) {
                return new BookMetadataHints(Arrays.asList(title, "Собачье сердце (Чудовищная история)"),
                        Collections.singletonList(author), "");
            }
        }
        if (title.equals(book.title) && author.equals(book.author)) return NONE;
        return new BookMetadataHints(title.equals(book.title) ? Collections.emptyList() : Collections.singletonList(title),
                author.equals(book.author) ? Collections.emptyList() : Collections.singletonList(author), "");
    }

    // Only strip a second title in a different script. Do not split two stories,
    // a range of volumes or arbitrary notes. Never change the download identity.
    private static final Pattern BILINGUAL = Pattern.compile(
            "^([^/\\[\\]]+)\\s+/\\s+([^/\\[\\]]+)$");
    private static final Pattern ORIGINAL = Pattern.compile(
            "\\[([^\\[\\]]{1,512})\\]$");
    private static final Pattern LANGUAGE = Pattern.compile("(?i)\\s*[-–—]\\s*[a-z]{2,3}$");
    private static final Pattern KIND = Pattern.compile("(?iu)\\[(роман|повесть|рассказ|пьеса)\\]$");
    private static final Pattern CYRILLIC = Pattern.compile("[А-Яа-яЁёІіЎўЇїЄє]");
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");

    private static boolean parallel(String a, String b) {
        return CYRILLIC.matcher(a).find() && !LATIN.matcher(a).find()
                && LATIN.matcher(b).find() && !CYRILLIC.matcher(b).find();
    }

    private static final Pattern VOLUME = Pattern.compile("(?i)(?:vol(?:ume)?|part|book|chapter)\\b.*");

    // Notes can be stacked, for example [Original-ru] [параллельный перевод].
    // Preserve unrecognized suffixes, especially volume and collection labels.
    private static String withoutOriginal(String title) {
        for (int i = 0; i < 4; i++) {
            Matcher note = ORIGINAL.matcher(title);
            if (!note.find()) break;
            String main = title.substring(0, note.start()).trim();
            if (main.isEmpty()) break;
            String other = note.group(1).trim();
            String key = CatalogDb.normalize(other);
            boolean edition = key.equals("litres") || key.equals("литрес") || key.equals("параллельный перевод")
                    || key.equals("параллельные тексты") || key.endsWith(" параллельные тексты");
            String original = LANGUAGE.matcher(other).replaceFirst("");
            boolean translated = parallel(main, original) && !VOLUME.matcher(original).matches()
                    && (!original.equals(other) || (original.length() > 3
                    && Character.isUpperCase(original.codePointAt(0)) && !original.matches(".*[0-9].*")));
            if (!edition && !translated && !other.startsWith("=")) break;
            title = main;
        }
        return title;
    }

    static String searchTitle(String title) {
        String main = withoutOriginal(title);
        Matcher kind = KIND.matcher(main);
        if (kind.find()) main = main.substring(0, kind.start()).trim();
        Matcher pair = BILINGUAL.matcher(main);
        if (pair.matches()) {
            if (parallel(pair.group(1), pair.group(2))) return pair.group(1).trim();
            if (parallel(pair.group(2), pair.group(1))) return pair.group(2).trim();
        }
        return main.isEmpty() ? title : main;
    }

    static final class WorkType {
        final String required;
        final boolean prose;

        WorkType(String title, String genres) {
            Matcher kind = KIND.matcher(withoutOriginal(title));
            required = kind.find() ? CatalogDb.normalize(kind.group(1)) : "";
            boolean fiction = false;
            for (String code : (genres == null ? "" : genres).split(":")) {
                if (code.startsWith("poetry") || code.contains("comic") || code.contains("graphic")
                        || code.contains("manga")) {
                    fiction = false;
                    break;
                }
                if (code.equals("sf") || code.startsWith("sf_") || code.startsWith("prose_") || code.startsWith("det_")
                        || code.startsWith("adv_") || code.equals("dystopian")) fiction = true;
            }
            String label = CatalogDb.normalize(title);
            prose = fiction && !label.contains("сборник") && !label.contains("антология")
                    && !label.contains("сценарий") && !label.contains("комикс");
        }

        boolean accepts(String type) {
            String key = CatalogDb.normalize(type);
            if (!required.isEmpty()) return required.equals(key);
            if (key.equals("отрывок") || key.equals("фрагмент") || key.equals("excerpt")) return false;
            return !prose || !(key.equals("стихотворение") || key.equals("графический роман")
                    || key.equals("комикс") || key.equals("киносценарий")
                    || key.equals("сборник") || key.equals("антология"));
        }
    }

    static String searchAuthor(String author) {
        Matcher name = PATRONYMIC.matcher(author);
        if (name.matches()) return name.group(2) + " " + name.group(1);
        switch (CatalogDb.normalize(author)) {
            case "конан дойль артур": return "Артур Конан Дойл";
            case "остин джейн": return "Джейн Остен";
            case "хемингуэй эрнест миллер": return "Эрнест Хемингуэй";
            default: return author;
        }
    }

    static boolean strugatskys(List<String> authors) {
        if (authors.size() != 2) return false;
        List<String> names = new ArrayList<>();
        for (String author : authors) names.add(CatalogDb.normalize(searchAuthor(author.trim())));
        return names.contains("аркадий стругацкий") && names.contains("борис стругацкий");
    }

    static boolean jointByline(List<String> authors, List<String> actual) {
        // The catalog frequently credits only Dumas for works jointly credited to
        // Dumas and Maquet. Never accept arbitrary extra or missing co-authors.
        if (actual.size() == 2 && authors.size() == 1
                && MetadataNames.sameAuthors(authors, Collections.singletonList("Александр Дюма"))) {
            return MetadataNames.sameAuthors(actual, Arrays.asList("Александр Дюма", "Огюст Маке"));
        }
        return actual.size() == 1 && strugatskys(authors)
                && CatalogDb.normalize(actual.get(0)).equals("аркадий и борис стругацкие");
    }

    private static BookMetadataHints tolkien(int id, String... titles) {
        return new BookMetadataHints(Arrays.asList(titles), TOLKIEN, FANTLAB + id);
    }
}
