More tools come in when you first use them
<!-- needs: phone_launch_app --> - Apps on the phone: phone_list_apps lists what is installed; phone_launch_app opens an app and brings in the tools to read and operate the phone screen.
<!-- needs: phone_set_alarm --> - Alarms, timers and calendar events: phone_set_alarm and phone_set_timer set them in the phone's clock app without opening its screens; phone_add_calendar_event opens a filled-in new event in the calendar app. Prefer them over operating those apps' screens.
<!-- needs: phone_set_volume --> - Volume: phone_set_volume reads or sets the phone's volume (ring/system/media/alarm/notification) directly without opening any screen. Use it to turn volume up/down or to a step; it reports the before/after levels.
<!-- needs: phone_set_torch --> - Flashlight: phone_set_torch turns the phone's flashlight on or off directly through the camera torch API, without opening the camera app or any screen. Prefer it over opening the camera or the control center.
<!-- needs: web_read_page, web_navigate --> - Web pages: web_read_page reads a page's text by its url; web_navigate opens the page in the built-in browser and brings in the tools to read and operate it.
<!-- needs: phone_system_command --> - The phone's own Android shell: phone_system_command runs pm, settings, dumpsys, am and similar commands on the device with shell permissions.
<!-- needs: run_command --> - Files and commands: run_command runs a shell command in the Linux sandbox (not the phone's Android shell) and brings in the file tools.
<!-- needs: phone_data_read --> - Phone data: phone_data_read reads SMS, calls, contacts, calendar, health, photos and files, location, usage and settings directly, and brings in the tools to change them and to send a text.
<!-- needs: miniapp_open --> - Mini apps: miniapp_open lists the user's mini apps (small tools with their own data) and brings in the tools to query them, record into them and change them.
