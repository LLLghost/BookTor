package ru.knigotor;

import android.os.Bundle;

import java.util.ArrayDeque;
import java.util.ArrayList;

/** Back stack shared by author, shelf and discovery navigation. */
final class CatalogHistory {
    private static final String KEY = "catalogParents";
    private final ArrayDeque<Bundle> parents = new ArrayDeque<>();

    void save(Bundle state) {
        state.putParcelableArrayList(KEY, new ArrayList<>(parents));
    }

    void restore(Bundle state) {
        ArrayList<Bundle> saved = state.getParcelableArrayList(KEY);
        parents.clear();
        if (saved != null) parents.addAll(saved);
    }

    void push(int tab, String catalogQuery, String scope, CatalogSearch.Query query,
              int first, int top, int scroll) {
        Bundle position = new Bundle();
        position.putInt("tab", tab);
        position.putString("author", query.author);
        position.putString("catalogQuery", catalogQuery);
        position.putString("query", query.text);
        position.putString("scope", scope);
        position.putString("language", query.language);
        position.putString("genre", query.genre);
        position.putStringArrayList("excluded", new ArrayList<>(query.excluded));
        position.putInt("sort", query.order);
        position.putInt("media", query.media);
        position.putInt("first", first);
        position.putInt("top", top);
        position.putInt("scroll", scroll);
        parents.addLast(position);
    }

    boolean hasParent() { return !parents.isEmpty(); }
    Bundle back() { return parents.pollLast(); }

    void keepTab(int tab) {
        parents.removeIf(parent -> parent.getInt("tab") != tab);
    }
}
