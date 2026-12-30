package io.softa.starter.user.dto;

/**
 * An entry as the settings page lists it.
 *
 * @param id          the entry's code
 * @param name        its display name
 * @param description where it shows
 * @param moduleId    the module it belongs to, null when none
 * @param visible     false when the tenant hides it
 */
public record UiEntryView(String id, String name, String description, String moduleId, boolean visible) {
}
