package io.softa.starter.user.dto;

import java.util.Set;

/** @param hiddenEntryIds every entry on the settings page that is to be hidden; empty to show them all */
public record UiEntrySaveRequest(Set<String> hiddenEntryIds) {
}
