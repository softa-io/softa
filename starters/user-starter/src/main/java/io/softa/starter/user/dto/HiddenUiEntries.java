package io.softa.starter.user.dto;

import java.util.Set;

/**
 * What a tenant's hidden entries take out of the interface.
 *
 * @param entryIds      the entries themselves
 * @param navigationIds the navigations they hide
 * @param permissionIds the permissions they hide
 */
public record HiddenUiEntries(Set<String> entryIds, Set<String> navigationIds, Set<String> permissionIds) {

    public static final HiddenUiEntries NONE = new HiddenUiEntries(Set.of(), Set.of(), Set.of());
}
