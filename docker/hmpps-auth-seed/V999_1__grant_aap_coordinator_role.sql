-- The seeded oastub client can't query the Assessment Platform API, which requires ROLE_AAP__COORDINATOR_RW
-- (or one of a few other AAP roles), so grant it here for the local/CI stack.
UPDATE oauth2_authorization_consent
SET authorities = authorities || ',ROLE_AAP__COORDINATOR_RW'
WHERE principal_name = 'hmpps-assess-risks-and-needs-oastub-ui';

UPDATE oauth_client_details
SET authorities = authorities || ', ROLE_AAP__COORDINATOR_RW'
WHERE client_id = 'hmpps-assess-risks-and-needs-oastub-ui';
