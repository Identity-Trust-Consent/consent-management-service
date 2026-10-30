-- Optional LOCAL demonstration only. Run after schema.sql in the new service DB.
-- Existing CMP master data can instead be imported, preserving its identifiers.
BEGIN;
INSERT INTO business_units(public_id, name, code)
VALUES ('11111111-1111-4111-8111-111111111111', 'Example Organization', 'EXAMPLE_ORG')
ON CONFLICT (code) DO NOTHING;

INSERT INTO user_attributes(name, pii)
VALUES ('email', TRUE) ON CONFLICT (name) DO NOTHING;

INSERT INTO consent_purposes(public_id, name, code, version, status, description, created_by, published_at)
VALUES ('22222222-2222-4222-8222-222222222222', 'Account Registration', 'ACCOUNT_SETUP', 1,
        'published', 'Create and manage an account', 'local-demo', CURRENT_TIMESTAMP)
ON CONFLICT (code, version) DO NOTHING;

INSERT INTO purposes_of_processing(name, code, description)
VALUES ('Account Verification', 'ACCOUNT_VERIFICATION', 'Verify the registered email address')
ON CONFLICT (code) DO NOTHING;

INSERT INTO processing_purposes(public_id, name, status, consent_purpose_id,
    purpose_of_processing_id, user_attribute_names, created_by)
SELECT '33333333-3333-4333-8333-333333333333', 'Verify email', 'published', cp.id,
       pop.id, ARRAY['email'], 'local-demo'
FROM consent_purposes cp CROSS JOIN purposes_of_processing pop
WHERE cp.code = 'ACCOUNT_SETUP' AND cp.version = 1 AND pop.code = 'ACCOUNT_VERIFICATION'
ON CONFLICT (consent_purpose_id, purpose_of_processing_id) DO NOTHING;
COMMIT;

-- Use these IDs in create-notice-template.json; they need not be 1.
SELECT bu.id AS business_unit_id, cp.id AS consent_purpose_id, pp.id AS processing_purpose_id
FROM business_units bu CROSS JOIN consent_purposes cp
JOIN processing_purposes pp ON pp.consent_purpose_id = cp.id
WHERE bu.code = 'EXAMPLE_ORG' AND cp.code = 'ACCOUNT_SETUP' AND cp.version = 1;
