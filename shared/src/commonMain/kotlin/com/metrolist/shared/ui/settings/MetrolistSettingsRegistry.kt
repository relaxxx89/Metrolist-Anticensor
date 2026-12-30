/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)
@file:Suppress("FunctionName", "ktlint:standard:no-wildcard-imports")

package com.metrolist.shared.ui.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.metrolist.shared.generated.resources.*
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource

@Composable
fun rememberMetrolistSettingsRegistry(
    host: SharedSettingsHost,
    @Suppress("UNUSED_PARAMETER") settingsRevision: Int,
): SettingsUiRegistry {
    val builder = SettingsUiRegistryBuilder()
    builder.registerAppearanceSettings(host)
    builder.registerPlaybackSettings(host)
    builder.registerContentSettings(host)
    builder.registerLyricsSettings(host)
    builder.registerPrivacySettings(host)

    @Composable
    fun customPage(
        id: SettingsPageId,
        title: String,
        subtitle: String?,
        icon: ImageVector,
        tone: SettingsTone,
    ) {
        if (id in host.availablePages) {
            val labels =
                when (id) {
                    SettingsPageId.STORAGE -> {
                        buildList {
                            addAll(
                                listOf(
                                    Res.string.downloads,
                                    Res.string.download_location,
                                    Res.string.clear_all_downloads,
                                    Res.string.song_cache,
                                    Res.string.max_song_cache_size,
                                    Res.string.clear_song_cache,
                                    Res.string.image_cache,
                                    Res.string.max_image_cache_size,
                                    Res.string.clear_image_cache,
                                ),
                            )
                            if (host.platform != SettingsPlatform.ANDROID) {
                                add(Res.string.enable_song_cache)
                            }
                            if (host.platform == SettingsPlatform.ANDROID) {
                                addAll(
                                    listOf(
                                        Res.string.song_cache_location,
                                        Res.string.song_cache_directory,
                                        Res.string.music_video_quality,
                                    ),
                                )
                            }
                            if (host.platform == SettingsPlatform.DESKTOP) {
                                add(Res.string.music_video_cache)
                            }
                            if (host.platform == SettingsPlatform.ANDROID || host.platform == SettingsPlatform.DESKTOP) {
                                addAll(
                                    listOf(
                                        Res.string.change_folder,
                                        Res.string.clear_music_video_cache,
                                        Res.string.animated_artwork_cache,
                                        Res.string.max_animated_artwork_cache_size,
                                        Res.string.clear_animated_artwork_cache,
                                    ),
                                )
                            }
                        }
                    }

                    SettingsPageId.BACKUP_RESTORE -> {
                        listOf(
                            Res.string.action_backup,
                            Res.string.action_restore,
                            Res.string.playlist_imports_title,
                            Res.string.import_provider_spotify,
                            Res.string.import_provider_apple_music,
                            Res.string.import_provider_deezer,
                            Res.string.import_provider_tidal,
                            Res.string.import_provider_amazon,
                            Res.string.import_provider_youtube,
                        )
                    }

                    SettingsPageId.ANDROID_AUTO -> {
                        listOf(
                            Res.string.android_auto_templates,
                            Res.string.android_auto_pinned_playlists,
                            Res.string.android_auto_pinned_playlist_mode,
                            Res.string.android_auto_song_playback_mode,
                            Res.string.android_auto_voice_search_name_conflict,
                            Res.string.android_auto_quick_add_playlist,
                        )
                    }

                    SettingsPageId.UPDATES -> {
                        listOf(
                            Res.string.updates_auto_check,
                            Res.string.updates_notifications,
                            Res.string.updates_changelogs,
                            Res.string.updates_check,
                        )
                    }

                    SettingsPageId.EQUALIZER -> {
                        listOf(
                            Res.string.metroeq_presets,
                            Res.string.metroeq_profiles,
                            Res.string.equalizer_create_custom,
                            Res.string.import_profile,
                            Res.string.eq_wizard,
                            Res.string.import_from_file,
                        )
                    }

                    SettingsPageId.DEVTOOLS -> {
                        buildList {
                            if (host.platform != SettingsPlatform.IOS) {
                                addAll(
                                    listOf(
                                        Res.string.crash_logs,
                                        Res.string.device_connect_title,
                                    ),
                                )
                            }
                            addAll(
                                listOf(
                                    Res.string.devtools_playback_client,
                                    Res.string.devtools_playback_client_automatic,
                                    Res.string.devtools_playback_client_sabr_first,
                                ),
                            )
                            if (host.platform == SettingsPlatform.ANDROID) {
                                addAll(
                                    listOf(
                                        Res.string.devtools_playback_benchmark_title,
                                        Res.string.devtools_playback_direct_clients,
                                        Res.string.devtools_playback_sabr_clients,
                                    ),
                                )
                            }
                        }
                    }

                    SettingsPageId.ABOUT -> {
                        listOf(
                            Res.string.credits_creator_section,
                            Res.string.credits_collaborators_section,
                            Res.string.brand_github,
                            Res.string.brand_discord,
                            Res.string.brand_telegram,
                            Res.string.credits_license_name,
                            Res.string.sponsor_developer,
                            Res.string.open_website,
                        )
                    }

                    SettingsPageId.UNCENSOR -> {
                        listOf(
                            Res.string.local_uncensor,
                            Res.string.local_uncensor_enable,
                            Res.string.local_uncensor_description,
                            Res.string.local_uncensor_extended,
                            Res.string.local_uncensor_extended_desc,
                            Res.string.local_uncensor_auto_stream,
                            Res.string.local_uncensor_auto_stream_desc,
                            Res.string.local_uncensor_download,
                            Res.string.local_uncensor_folder,
                            Res.string.local_uncensor_folder_hint,
                            Res.string.local_uncensor_update,
                            Res.string.local_uncensor_empty,
                            Res.string.local_uncensor_count,
                            Res.string.local_uncensor_found,
                            Res.string.local_uncensor_missing,
                            Res.string.local_uncensor_missing_stream,
                            Res.string.local_uncensor_auto_folder,
                            Res.string.local_uncensor_update_error,
                            Res.string.local_uncensor_bind,
                            Res.string.local_uncensor_exclude,
                            Res.string.local_uncensor_reset,
                            Res.string.local_uncensor_error,
                            Res.string.uncensor_menu_bind,
                            Res.string.uncensor_menu_choose_for,
                            Res.string.uncensor_menu_exclude,
                            Res.string.uncensor_menu_reset,
                            Res.string.uncensor_menu_replaced,
                            Res.string.uncensor_menu_badge,
                            Res.string.uncensor_menu_found,
                            Res.string.uncensor_menu_error,
                            Res.string.uncensor_ab_badge,
                            Res.string.uncensor_ab_badge_original,
                            Res.string.uncensor_ab_unavailable,
                            Res.string.uncensor_ab_to_original,
                            Res.string.uncensor_ab_to_uncensored,
                            Res.string.uncensor_ab_switching,
                            Res.string.uncensor_ab_original_unavailable,
                            Res.string.uncensor_ab_local_unavailable,
                            Res.string.uncensor_ios_session_original,
                            Res.string.uncensor_ios_session_original_desc,
                            Res.string.uncensor_manager_stats,
                            Res.string.uncensor_manager_stats_rules,
                            Res.string.uncensor_manager_rules_title,
                            Res.string.uncensor_manager_rules_empty,
                            Res.string.uncensor_manager_search_hint,
                            Res.string.uncensor_manager_excluded,
                            Res.string.uncensor_manager_reset_action,
                            Res.string.uncensor_manager_matches_title,
                            Res.string.uncensor_manager_no_matches,
                            Res.string.uncensor_manager_preview,
                            Res.string.uncensor_manager_stop_preview,
                            Res.string.uncensor_manager_use,
                            Res.string.uncensor_manager_preview_local_only,
                            Res.string.uncensor_manager_preview_paused_only,
                            Res.string.uncensor_manager_preview_unavailable,
                            Res.string.uncensor_manager_now_playing_local,
                            Res.string.uncensor_manager_now_playing_stream,
                            Res.string.uncensor_manager_journal_title,
                            Res.string.uncensor_manager_journal_empty,
                            Res.string.uncensor_manager_journal_local,
                            Res.string.uncensor_manager_duration,
                            Res.string.uncensor_manager_selected,
                            Res.string.uncensor_notice_replaced,
                            Res.string.uncensor_diag_title,
                            Res.string.uncensor_diag_updated,
                            Res.string.uncensor_diag_sources,
                            Res.string.uncensor_diag_coverage,
                            Res.string.uncensor_diag_censored_library,
                            Res.string.uncensor_diag_not_replaced,
                            Res.string.uncensor_diag_last_error,
                            Res.string.uncensor_setup_title,
                            Res.string.uncensor_setup_step_folder,
                            Res.string.uncensor_setup_step_catalog,
                            Res.string.uncensor_setup_step_done,
                            Res.string.uncensor_virtual_title,
                            Res.string.uncensor_virtual_body,
                            Res.string.uncensor_virtual_download_all,
                            Res.string.uncensor_virtual_none,
                            Res.string.uncensor_rules_export,
                            Res.string.uncensor_rules_import,
                            Res.string.uncensor_rules_exported,
                            Res.string.uncensor_rules_imported,
                            Res.string.uncensor_rules_failed,
                            Res.string.uncensor_history_title,
                            Res.string.uncensor_android_setup_title,
                            Res.string.uncensor_android_setup_folder_ok,
                            Res.string.uncensor_android_setup_folder_missing,
                            Res.string.uncensor_android_setup_catalog_ok,
                            Res.string.uncensor_android_setup_catalog_missing,
                            Res.string.uncensor_android_setup_indexed_ok,
                            Res.string.uncensor_android_setup_indexed_missing,
                            Res.string.uncensor_android_diag_title,
                            Res.string.uncensor_android_diag_catalog,
                            Res.string.uncensor_android_diag_indexed,
                            Res.string.uncensor_android_diag_coverage,
                            Res.string.uncensor_android_diag_coverage_pending,
                            Res.string.uncensor_android_diag_coverage_unavailable,
                            Res.string.uncensor_android_virtual_title,
                            Res.string.uncensor_android_virtual_count,
                            Res.string.uncensor_android_virtual_empty,
                            Res.string.uncensor_android_virtual_download_all,
                            Res.string.uncensor_android_virtual_progress,
                            Res.string.uncensor_android_virtual_done,
                            Res.string.uncensor_android_history_title,
                            Res.string.uncensor_android_history_empty,
                            Res.string.uncensor_android_history_local,
                            Res.string.uncensor_android_history_stream,
                            Res.string.uncensor_android_rules_export,
                            Res.string.uncensor_android_rules_import,
                            Res.string.uncensor_android_rules_exported,
                            Res.string.uncensor_android_rules_imported,
                            Res.string.uncensor_android_rules_export_error,
                            Res.string.uncensor_android_rules_import_error,
                            Res.string.uncensor_android_rules_filename,
                            Res.string.uncensor_android_play_original,
                            Res.string.uncensor_android_play_uncensored,
                            Res.string.uncensor_android_session_only,
                            Res.string.uncensor_android_next_play,
                            Res.string.uncensor_desktop_diag_checklist_title,
                            Res.string.uncensor_desktop_diag_check_folder,
                            Res.string.uncensor_desktop_diag_check_catalog,
                            Res.string.uncensor_desktop_diag_check_index,
                            Res.string.uncensor_desktop_diag_status_ok,
                            Res.string.uncensor_desktop_diag_status_missing,
                            Res.string.uncensor_desktop_diag_status_empty,
                            Res.string.uncensor_desktop_diag_catalog_summary,
                            Res.string.uncensor_desktop_diag_index_summary,
                            Res.string.uncensor_desktop_diag_coverage,
                            Res.string.uncensor_desktop_diag_coverage_matched,
                            Res.string.uncensor_desktop_diag_library_unavailable,
                            Res.string.uncensor_desktop_diag_never,
                            Res.string.uncensor_desktop_virtual_title,
                            Res.string.uncensor_desktop_virtual_empty,
                            Res.string.uncensor_desktop_virtual_count,
                            Res.string.uncensor_desktop_virtual_unavailable,
                            Res.string.uncensor_desktop_virtual_download_all,
                            Res.string.uncensor_desktop_virtual_download_all_desc,
                            Res.string.uncensor_desktop_virtual_download_progress,
                            Res.string.uncensor_desktop_virtual_download_summary,
                            Res.string.uncensor_desktop_rules_export,
                            Res.string.uncensor_desktop_rules_export_desc,
                            Res.string.uncensor_desktop_rules_import,
                            Res.string.uncensor_desktop_rules_import_desc,
                            Res.string.uncensor_desktop_rules_export_error,
                            Res.string.uncensor_desktop_rules_import_error,
                            Res.string.uncensor_desktop_proxy_title,
                            Res.string.uncensor_desktop_proxy_enable,
                            Res.string.uncensor_desktop_proxy_enable_desc,
                            Res.string.uncensor_desktop_proxy_type,
                            Res.string.uncensor_desktop_proxy_type_http,
                            Res.string.uncensor_desktop_proxy_type_https,
                            Res.string.uncensor_desktop_proxy_type_socks5,
                            Res.string.uncensor_desktop_proxy_host,
                            Res.string.uncensor_desktop_proxy_port,
                            Res.string.uncensor_desktop_proxy_username,
                            Res.string.uncensor_desktop_proxy_password,
                            Res.string.uncensor_desktop_proxy_restart,
                            Res.string.uncensor_desktop_proxy_restart_desc,
                            Res.string.uncensor_desktop_proxy_invalid,
                            Res.string.uncensor_desktop_render,
                            Res.string.uncensor_desktop_render_desc,
                            Res.string.uncensor_desktop_render_dialog_title,
                            Res.string.uncensor_desktop_render_progress,
                            Res.string.uncensor_desktop_render_progress_unknown,
                            Res.string.uncensor_desktop_render_done,
                            Res.string.uncensor_desktop_render_failed,
                            Res.string.uncensor_desktop_render_ffmpeg_missing,
                            Res.string.uncensor_desktop_render_invalid_source,
                            Res.string.uncensor_desktop_render_probe_failed,
                            Res.string.uncensor_page_subtitle_off,
                            Res.string.uncensor_page_subtitle_on,
                            Res.string.uncensor_page_open_settings,
                            Res.string.uncensor_page_setup_action,
                        )
                    }

                    else -> {
                        emptyList()
                    }
                }
            builder.customPage(id, title, subtitle, icon, tone, labels.map { stringResource(it) })
        }
    }

    customPage(
        SettingsPageId.EQUALIZER,
        stringResource(Res.string.metroeq),
        stringResource(Res.string.settings_equalizer_overview),
        MetrolistIcons.Outlined.BarChart,
        SettingsTone.PURPLE,
    )
    customPage(
        SettingsPageId.ANDROID_AUTO,
        stringResource(Res.string.android_auto_title),
        stringResource(Res.string.settings_android_auto_overview),
        MetrolistIcons.Outlined.Settings,
        SettingsTone.ORANGE,
    )
    customPage(
        SettingsPageId.STORAGE,
        stringResource(Res.string.storage),
        host.storageSummary,
        MetrolistIcons.Outlined.Storage,
        SettingsTone.GOLD,
    )
    customPage(
        SettingsPageId.UNCENSOR,
        stringResource(Res.string.local_uncensor),
        host.uncensorSummary,
        MetrolistIcons.Outlined.Tune,
        SettingsTone.PURPLE,
    )
    customPage(
        SettingsPageId.BACKUP_RESTORE,
        stringResource(Res.string.backup_restore_title),
        stringResource(Res.string.settings_backup_restore_description),
        MetrolistIcons.Outlined.SettingsBackupRestore,
        SettingsTone.GOLD,
    )
    customPage(
        SettingsPageId.UPDATES,
        stringResource(Res.string.settings_updates_title),
        settingsPageSubtitle(stringResource(Res.string.settings_updates_overview), host.updateSummary),
        MetrolistIcons.Outlined.Update,
        SettingsTone.NEUTRAL,
    )
    customPage(
        SettingsPageId.DEVTOOLS,
        stringResource(Res.string.devtools_title),
        stringResource(Res.string.settings_devtools_overview),
        MetrolistIcons.Outlined.Settings,
        SettingsTone.NEUTRAL,
    )
    customPage(
        SettingsPageId.ABOUT,
        stringResource(Res.string.settings_about_title),
        stringResource(Res.string.settings_about_overview),
        MetrolistIcons.Outlined.Info,
        SettingsTone.NEUTRAL,
    )
    customPage(
        SettingsPageId.UPDATE_DETAILS,
        stringResource(Res.string.updates_title),
        stringResource(Res.string.settings_release_overview),
        MetrolistIcons.Outlined.Update,
        SettingsTone.NEUTRAL,
    )
    customPage(
        SettingsPageId.PLAYBACK_BENCHMARK,
        stringResource(Res.string.devtools_playback_benchmark_title),
        stringResource(Res.string.devtools_playback_benchmark_description),
        MetrolistIcons.Outlined.Settings,
        SettingsTone.NEUTRAL,
    )
    customPage(
        SettingsPageId.SUPPORTED_LINKS,
        stringResource(Res.string.settings_open_supported_links_title),
        stringResource(Res.string.settings_supported_links_overview),
        MetrolistIcons.Outlined.AddLink,
        SettingsTone.BLUE,
    )

    builder.rootGroup(
        stringResource(Res.string.settings_interface),
        SettingsPageId.APPEARANCE,
        SettingsPageId.CONTENT,
    )
    builder.rootGroup(
        stringResource(Res.string.settings_playback),
        SettingsPageId.PLAYER,
        SettingsPageId.LYRICS,
    )
    builder.rootGroup(stringResource(Res.string.settings_privacy_security), SettingsPageId.PRIVACY)
    builder.rootGroup(
        stringResource(Res.string.settings_storage_data),
        *listOf(SettingsPageId.STORAGE, SettingsPageId.BACKUP_RESTORE)
            .filter {
                it in host.availablePages
            }.toTypedArray(),
    )
    if (SettingsPageId.UNCENSOR in host.availablePages) {
        builder.rootGroup(
            stringResource(Res.string.local_uncensor),
            SettingsPageId.UNCENSOR,
        )
    }
    builder.rootGroup(
        stringResource(Res.string.settings_application_about),
        *listOf(
            SettingsPageId.UPDATES,
            SettingsPageId.ANDROID_AUTO,
            SettingsPageId.SUPPORTED_LINKS,
            SettingsPageId.ABOUT,
            SettingsPageId.DEVTOOLS,
        ).filter { it in host.availablePages }
            .toTypedArray(),
    )
    return organizeSettingsRegistry(builder.build())
}
