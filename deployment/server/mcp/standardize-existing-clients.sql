-- Remove retired MCP-only policy keys from existing OAuth client registrations.
-- This migration is idempotent, does not rotate credentials, and does not print secrets.
SET NAMES utf8mb4;
USE maxkey;

UPDATE mxk_apps_oauth_client_details
SET ADDITIONAL_INFORMATION = NULLIF(
        JSON_UNQUOTE(
            JSON_REMOVE(
                ADDITIONAL_INFORMATION,
                '$.mcp_enabled',
                '$.mcp_introspection',
                '$.mcp_resource',
                '$.delegation_type'
            )
        ),
        '{}'
    )
WHERE ADDITIONAL_INFORMATION IS NOT NULL
  AND JSON_VALID(ADDITIONAL_INFORMATION)
  AND JSON_CONTAINS_PATH(
        ADDITIONAL_INFORMATION,
        'one',
        '$.mcp_enabled',
        '$.mcp_introspection',
        '$.mcp_resource',
        '$.delegation_type'
    );

-- Public clients must use the standard no-secret authentication method.
UPDATE mxk_apps_oauth_client_details
SET ADDITIONAL_INFORMATION = JSON_OBJECT('token_endpoint_auth_method', 'none')
WHERE CLIENT_ID = 'voion-agent-public';

-- The service account and introspection caller are confidential clients.
UPDATE mxk_apps_oauth_client_details
SET ADDITIONAL_INFORMATION = JSON_OBJECT('token_endpoint_auth_method', 'client_secret_basic')
WHERE CLIENT_ID IN ('voion-mcp-service', 'voion-mcp-introspect');

-- Detect malformed rows without echoing policies or credentials.
SELECT CLIENT_ID
FROM mxk_apps_oauth_client_details
WHERE CLIENT_ID IN ('voion-agent-public', 'voion-mcp-service', 'voion-mcp-introspect')
  AND (ADDITIONAL_INFORMATION IS NULL OR NOT JSON_VALID(ADDITIONAL_INFORMATION));
