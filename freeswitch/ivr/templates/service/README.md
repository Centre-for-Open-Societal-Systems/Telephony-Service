# Add a service

Copy this directory to `ivr/services/<service-id>/` and customize `module.lua`.
Set a stable service ID and submission type. Keep any service-specific data in
the `service_data` JSON object on the channel.

1. Pick a free digit and add the service to `ivr/registry.lua`.
2. Add an English and Amharic `menu-option.wav` that announce that digit.
   Add the service's other prompts in the same language directories.
3. Add those prompt paths to `ivr/assets.json`.
4. Register a `ServicePayloadMapper` under lead-service `features/` and
   coordinate downstream routing for the new service ID with the central lead API.
5. Exercise both languages, early hangup and the specific service flow in staging.

The template plays an acknowledgement. Replace that flow with the input or media
collection the service needs. The shared menus, caller context and delivery
components can stay in place.
