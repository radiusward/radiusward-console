-- The layout tests' data: the sink's and the servers' tables as they are, filled with the longest values a page shows
-- (long user names, the longest end reasons and denials, 262 GB, IPv6 prefixes), which is what makes a table too wide.
-- {nas} is the NAS entry's id the test's servers know.
CREATE TABLE accounting_session (session_key uuid PRIMARY KEY, nas_id integer NOT NULL, acct_session_id text,
  user_name text, calling_station_id text, framed_ip inet, nas_ip inet, state smallint NOT NULL DEFAULT 0,
  close_cause smallint NOT NULL DEFAULT 0, terminate_cause integer, status_type smallint NOT NULL DEFAULT 1,
  session_seconds bigint, input_octets bigint NOT NULL, output_octets bigint NOT NULL, started_at timestamptz,
  last_received_at timestamptz NOT NULL, stopped_at timestamptz, quality_flags integer NOT NULL DEFAULT 0,
  projection_version bigint NOT NULL DEFAULT 1, nas_device text, acct_multi_session_id text,
  virtual_server text DEFAULT 'default', called_station_id text, nas_port_id text, nas_port_type integer,
  framed_ipv6_prefix inet, delegated_ipv6_prefix inet);
-- open: Wi-Fi with long SSIDs, wired on long port names, VPN; a third gone quiet; a few with huge traffic
INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name, calling_station_id, framed_ip, nas_ip,
  input_octets, output_octets, started_at, last_received_at, stopped_at, virtual_server, called_station_id, nas_port_id,
  nas_port_type, framed_ipv6_prefix, delegated_ipv6_prefix)
SELECT md5('open' || g)::uuid, {nas}, 'OPEN-' || g, 'firstname.lastname' || g,
  upper(substr(md5('mac' || g), 1, 2) || '-' || substr(md5('mac' || g), 3, 2) || '-' || substr(md5('mac' || g), 5, 2)
    || '-' || substr(md5('mac' || g), 7, 2) || '-' || substr(md5('mac' || g), 9, 2) || '-' || substr(md5('mac' || g), 11, 2)),
  ('10.' || (g % 250) || '.' || (g % 199) || '.' || (g % 250 + 1))::inet, '10.0.4.17',
  CASE WHEN g % 20 = 0 THEN 262000000000 ELSE g * 1000003 END, CASE WHEN g % 20 = 0 THEN 99000000000 ELSE g * 7000001 END,
  now() - (g * interval '7 minutes') - interval '2 days',
  CASE WHEN g % 3 = 0 THEN now() - interval '25 minutes' ELSE now() - interval '1 minute' END, NULL,
  CASE WHEN g % 7 = 0 THEN 'harbour-guests' ELSE 'default' END,
  CASE WHEN g % 3 <> 2 THEN 'A4-83-E7-00-11-' || lpad((g % 99)::text, 2, '0') || ':'
    || (ARRAY['Conference-5G-Building-North', 'Lobby Wi-Fi', 'staff', 'eduroam', 'IoT-Sensors'])[g % 5 + 1] END,
  CASE WHEN g % 3 = 2 THEN 'GigabitEthernet' || (g % 9) || '/0/' || (g % 48) END,
  CASE WHEN g % 3 = 2 THEN 15 ELSE 19 END,
  CASE WHEN g % 4 = 0 THEN ('2001:db8:' || to_hex(g) || ':400::/56')::inet END,
  CASE WHEN g % 4 = 0 THEN ('2001:db8:ffff:' || to_hex(g) || '00::/56')::inet END
FROM generate_series(1, 120) g;
-- ended today: every way a session ends, the long ones among them
INSERT INTO accounting_session (session_key, nas_id, acct_session_id, user_name, calling_station_id, framed_ip,
  input_octets, output_octets, started_at, last_received_at, stopped_at, session_seconds, close_cause, terminate_cause,
  virtual_server, called_station_id, nas_port_id, nas_port_type)
SELECT md5('ended' || g)::uuid, {nas}, 'ENDED-' || g, 'firstname.lastname' || (g + 500),
  'A0-B1-C2-' || lpad(to_hex(g % 256), 2, '0') || '-' || lpad(to_hex(g % 255), 2, '0') || '-' || lpad(to_hex(g % 254), 2, '0'),
  ('10.30.' || (g % 250) || '.' || (g % 250 + 1))::inet,
  CASE WHEN g % 15 = 0 THEN 262000000000 ELSE g * 900007 END, g * 5000011,
  now() - interval '5 hours' - g * interval '1 minute', now() - interval '3 hours', now() - g * interval '50 seconds',
  7200 + g, (ARRAY[1, 1, 1, 3, 2, 4])[g % 6 + 1], (ARRAY[1, 2, 5, 6, 8, 18, 4, 15])[g % 8 + 1],
  'default', CASE WHEN g % 2 = 0 THEN 'A4-83-E7-00-22-11:Conference-5G-Building-North' END,
  CASE WHEN g % 2 = 1 THEN 'GigabitEthernet' || (g % 9) || '/0/' || (g % 48) END, CASE WHEN g % 2 = 0 THEN 19 ELSE 15 END
FROM generate_series(1, 120) g;

CREATE TABLE accounting_event (commit_day date NOT NULL, event_id uuid NOT NULL, log_position bigint NOT NULL,
  received_at timestamptz NOT NULL, source_event_at timestamptz, nas_id integer NOT NULL, server_id integer NOT NULL,
  session_key uuid, acct_session_id text, status_type smallint NOT NULL, outcome smallint, session_seconds bigint,
  input_octets bigint NOT NULL, output_octets bigint NOT NULL, user_name text, framed_ip inet, nas_ip inet,
  calling_station_id text, terminate_cause integer, quality_flags integer NOT NULL DEFAULT 0, attribute_format smallint,
  attributes jsonb, raw_attributes bytea, nas_device text, acct_multi_session_id text, virtual_server text DEFAULT 'default',
  called_station_id text, nas_port_id text, nas_port_type integer, framed_ipv6_prefix inet, delegated_ipv6_prefix inet,
  PRIMARY KEY (commit_day, event_id));
INSERT INTO accounting_event (commit_day, event_id, log_position, received_at, source_event_at, nas_id, server_id,
  session_key, acct_session_id, status_type, session_seconds, input_octets, output_octets, user_name, framed_ip, nas_ip,
  calling_station_id, terminate_cause, attributes, virtual_server, called_station_id, nas_port_id, framed_ipv6_prefix)
SELECT (now() - g * interval '20 seconds')::date, md5('event' || g)::uuid, g, now() - g * interval '20 seconds',
  now() - g * interval '20 seconds' - interval '1 second', {nas}, 1 + g % 3, md5('open' || (g % 120 + 1))::uuid,
  'OPEN-' || (g % 120 + 1), (ARRAY[1, 3, 3, 2])[g % 4 + 1], g * 60, g * 1000003, g * 7000001,
  'firstname.lastname' || (g % 120 + 1), ('10.' || (g % 250) || '.' || (g % 199) || '.1')::inet, '10.0.4.17',
  'A4-83-E7-' || lpad(to_hex(g % 256), 2, '0') || '-00-11', CASE WHEN g % 4 = 3 THEN (ARRAY[2, 5, 18])[g % 3 + 1] END,
  '{"Cisco-AVPair": ["ip:vrf-id=guest-vrf-with-a-long-name", "subscriber:accounting-list=default"], "Class": ["0x47"]}',
  'default', 'A4-83-E7-00-11-' || lpad((g % 99)::text, 2, '0') || ':Conference-5G-Building-North',
  'GigabitEthernet' || (g % 9) || '/0/' || (g % 48), ('2001:db8:' || to_hex(g) || ':400::/56')::inet
FROM generate_series(1, 150) g;

CREATE TABLE auth_log (id bigserial PRIMARY KEY, authdate timestamptz NOT NULL, nas text NOT NULL, username text,
  calling_station_id text, reply text NOT NULL, reason text, virtual_server text NOT NULL DEFAULT 'default',
  protocol text NOT NULL DEFAULT 'radius', command text, server_id integer, method text, nas_port_type text, store text,
  groups text, reply_summary text, one_time_code boolean, nas_port_id text, called_station_id text);
INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, virtual_server, protocol, command,
  server_id, method, nas_port_type, store, groups, reply_summary, one_time_code, nas_port_id, called_station_id)
SELECT now() - g * interval '3 minutes', CASE WHEN g % 5 = 0 THEN 'core-switch-building-north-1' ELSE 'ap-hall-03' END,
  'firstname.lastname' || (g % 40), 'A4-83-E7-' || lpad(to_hex(g % 256), 2, '0') || '-00-11',
  CASE WHEN g % 2 = 0 THEN 'Access-Accept' ELSE 'Access-Reject' END,
  CASE WHEN g % 2 = 1 THEN (ARRAY['wrong password', 'user not in any store',
    'CHAP not allowed for the user''s store (no cleartext password kept)', 'outside Login-Time Wk0800-1800',
    'credentials or method rejected'])[g % 5 + 1] END,
  CASE WHEN g % 7 = 0 THEN 'harbour-guests' ELSE 'default' END, 'radius', NULL, 1 + g % 3,
  (ARRAY['PEAP', 'EAP-TLS', 'PAP', 'MS-CHAPv2'])[g % 4 + 1], CASE WHEN g % 3 = 2 THEN 'Ethernet' ELSE 'Wireless-802.11' END,
  'local', 'staff,vpn-users', 'IP 10.20.76.35 · VLAN 130 · Session-Timeout 28800 · Filter-Id staff-acl', g % 3 = 0,
  CASE WHEN g % 3 = 2 THEN 'GigabitEthernet' || (g % 9) || '/0/' || (g % 48) END,
  CASE WHEN g % 3 <> 2 THEN 'A4-83-E7-00-11-' || lpad((g % 99)::text, 2, '0') || ':Conference-5G-Building-North' END
FROM generate_series(1, 200) g;
-- the login traced below: its traces are listed in the panel, with the longest names and reason
INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, virtual_server, server_id, method, nas_port_type)
VALUES (now() - interval '9 minutes', 'harbour-core-distribution-switch-07', 'harbour.long-name.contractor-17@corp.example.org',
  '3C-22-FB-91-0E-4A', 'Access-Reject', 'client certificate''s revocation status unknown', 'default', 1, 'EAP-TLS', 'Ethernet');
-- TACACS+: logins, and the longest denial a command gets
INSERT INTO auth_log (authdate, nas, username, calling_station_id, reply, reason, protocol, command, server_id, method)
SELECT now() - g * interval '4 minutes', 'core-switch-building-north-1', 'network.administrator' || (g % 5), '10.8.0.' || g,
  CASE WHEN g % 2 = 0 THEN 'Access-Accept' ELSE 'Access-Reject' END,
  CASE WHEN g % 2 = 1 THEN 'TACACS+ authorization of configure terminal interface GigabitEthernet1/0/12: denied by'
    || ' show-only of line 16' END, 'tacacs',
  CASE WHEN g % 3 > 0 THEN 'configure terminal interface GigabitEthernet1/0/12' END, 1, 'ASCII'
FROM generate_series(1, 40) g;

CREATE TABLE sink_settings (sink text PRIMARY KEY, mode text NOT NULL, events_retention_seconds bigint NOT NULL,
  sessions_retention_seconds bigint NOT NULL, tacacs_retention_seconds bigint NOT NULL,
  updated_at timestamptz NOT NULL DEFAULT now());
INSERT INTO sink_settings VALUES ('pg', 'sessions+events', 7776000, 34560000, 2592000, now());
CREATE TABLE auth_trace (id bigserial PRIMARY KEY, traced_at timestamptz NOT NULL, server_id integer NOT NULL,
    virtual_server text NOT NULL, condition_id text, username text, calling_station_id text, nas text,
    decision text NOT NULL, micros bigint NOT NULL, request text, steps jsonb NOT NULL, reply text, conversation text,
    round integer, protocol text NOT NULL DEFAULT 'radius');
INSERT INTO auth_trace (traced_at, server_id, virtual_server, condition_id, username, calling_station_id, nas, decision,
    micros, steps, conversation, round, protocol) VALUES
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Challenge', 311, '[{"stage": "request", "text": "request: User-Name = harbour.long-name.contractor-17@corp.example.org, EAP-Message = <10 bytes>, Message-Authenticator = <16 bytes>"}, {"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "eap", "text": "EAP identity harbour.long-name.contractor-17@corp.example.org: a new conversation, PEAP offered first"}, {"stage": "eap", "text": "EAP round 1 of PEAP: 1 byte to the device, waiting for its answer"}]', 'ex1', 1, 'radius'),
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Challenge', 241, '[{"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "eap", "text": "EAP Nak: the device does not do PEAP and asks for EAP-TLS; EAP-TLS started"}]', 'ex1', 2, 'radius'),
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Challenge', 900, '[{"stage": "request", "text": "request: User-Name = harbour.long-name.contractor-17@corp.example.org, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, State = 0xb4bfbd83fbc6b11e8c852e6eaf73059eb4bfbd83fbc6b11e8c852e6eaf73059e"}, {"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "eap", "text": "EAP round 3 of EAP-TLS: 1 bytes to the device, waiting for its answer"}]', 'ex1', 3, 'radius'),
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Challenge', 900, '[{"stage": "request", "text": "request: User-Name = harbour.long-name.contractor-17@corp.example.org, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, State = 0xb4bfbd83fbc6b11e8c852e6eaf73059eb4bfbd83fbc6b11e8c852e6eaf73059e"}, {"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "eap", "text": "EAP round 4 of EAP-TLS: 1029 bytes to the device, waiting for its answer"}]', 'ex1', 4, 'radius'),
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Challenge', 900, '[{"stage": "request", "text": "request: User-Name = harbour.long-name.contractor-17@corp.example.org, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, EAP-Message = <253 bytes>, State = 0xb4bfbd83fbc6b11e8c852e6eaf73059eb4bfbd83fbc6b11e8c852e6eaf73059e"}, {"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "eap", "text": "EAP round 5 of EAP-TLS: 888 bytes to the device, waiting for its answer"}]', 'ex1', 5, 'radius'),
(now() - interval '9 minutes', 1, 'default', 't1', 'harbour.long-name.contractor-17@corp.example.org', '3C-22-FB-91-0E-4A', 'harbour-core-distribution-switch-07', 'Access-Reject', 724, '[{"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "decision", "text": "TLS handshake failed: (certificate_required) Empty client certificate chain"}, {"stage": "decision", "text": "EAP method failed"}, {"stage": "reply", "text": "reply: EAP-Message = <4 bytes>"}]', 'ex1', 6, 'radius'),
(now() - interval '7 minutes', 1, 'default', 't2', 'alice', '3C-22-FB-91-0E-4A', 'ap-hall-03', 'Access-Accept', 640, '[{"stage": "request", "text": "request: User-Name = alice, User-Password = <16 bytes>"}, {"stage": "store", "text": "user found in store harbour-staff-directory"}, {"stage": "group", "text": "group applies: building-access"}, {"stage": "check", "text": "Auth-Type: PAP"}, {"stage": "reply", "text": "reply: Tunnel-Private-Group-Id = 150"}]', NULL, NULL, 'radius'),
(now() - interval '5 minutes', 1, 'default', 't2', 'dave', '10.8.0.22', 'core-sw-1', 'Access-Reject', 300, '[{"stage": "request", "text": "request: TACACS+ authorization of configure terminal, service shell, privilege 1"}, {"stage": "group", "text": "group membership of dave: helpdesk"}, {"stage": "rule", "text": "rule at line 15 of the TACACS+ rules matches dave on core-sw-1"}, {"stage": "decision", "text": "denied by show-only of line 15, pattern show (running-config|startup-config|tech-support).*"}]', NULL, NULL, 'tacacs');
