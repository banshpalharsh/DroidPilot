package dev.droidpilot.agent

/**
 * Categories for every tool the relay can route to this device.
 * Must match relay/src/tools.ts; relay/test/e2e.test.ts checks this file.
 */
object ToolCatalog {
    val categories: Map<String, Category> = mapOf(
        // device
        "device_info" to Category.READ,
        "list_installed_apps" to Category.READ,
        "launch_app" to Category.NORMAL,
        "open_url" to Category.NORMAL,
        "get_active_window" to Category.READ,
        "get_screen_snapshot" to Category.READ,
        // ui
        "get_ui_tree" to Category.READ,
        "find_ui_elements" to Category.READ,
        "tap_element" to Category.NORMAL,
        "tap_coordinates" to Category.NORMAL,
        "long_press" to Category.NORMAL,
        "swipe" to Category.NORMAL,
        "scroll" to Category.NORMAL,
        "type_text" to Category.NORMAL,
        "press_back" to Category.NORMAL,
        "press_home" to Category.NORMAL,
        "wait_for_element" to Category.READ,
        "execute_ui_sequence" to Category.NORMAL,
        // browser
        "browser_open" to Category.NORMAL,
        "browser_navigate" to Category.NORMAL,
        "browser_go_back" to Category.NORMAL,
        "browser_reload" to Category.NORMAL,
        "browser_get_info" to Category.READ,
        "browser_get_dom" to Category.READ,
        "browser_get_html" to Category.READ,
        "browser_query_selector" to Category.READ,
        "browser_click" to Category.NORMAL,
        "browser_type" to Category.NORMAL,
        "browser_eval" to Category.NORMAL,
        "browser_console" to Category.READ,
        "browser_network_requests" to Category.READ,
        "browser_screenshot" to Category.READ,
        "browser_clear_data" to Category.SENSITIVE,
        // eruda
        "eruda_status" to Category.READ,
        "eruda_open_console" to Category.NORMAL,
        "eruda_inspect_dom" to Category.NORMAL,
        "eruda_inspect_styles" to Category.READ,
        "eruda_inspect_network" to Category.READ,
        "eruda_execute_javascript" to Category.NORMAL,
        // screen
        "request_screen_capture_permission" to Category.NORMAL,
        "capture_screen" to Category.READ,
        "get_screen_dimensions" to Category.READ,
        // files
        "list_accessible_files" to Category.READ,
        "read_file" to Category.READ,
        "create_file" to Category.NORMAL,
        "write_file" to Category.SENSITIVE,
        "delete_file" to Category.DESTRUCTIVE,
    )

    /** Tools allowed inside execute_ui_sequence. */
    val sequenceSteps = setOf(
        "launch_app", "tap_element", "tap_coordinates", "long_press", "swipe", "scroll", "type_text",
        "press_back", "press_home", "wait_for_element", "find_ui_elements", "get_active_window", "sleep",
    )
}
