"""Host window: devices, pairing and settings, in its own process while it is open.

The host starts `remote-control --window` and talks to it over the child's stdin and stdout,
one JSON object per line. Host to window: `status`, `pairing`, `focus`. Window to host:
`remove_device`, `set_setting`, `open_logs`.
"""
