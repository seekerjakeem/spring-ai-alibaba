-- Read-only queries behind docs/workspace-resources.json (run against the local admin DB).
-- Only non-credential columns are selected: provider.credential, model_config.api_key and
-- mcp_server.deploy_config / detail_config are never read.
SELECT 'model', provider, model_id, mode FROM admin.model WHERE enable = 1 AND type = 'llm' ORDER BY id;
-- knowledge_base.total_docs is not maintained; count the real rows instead.
SELECT 'kb', kb.kb_id, kb.name, COALESCE(kb.description, ''),
       (SELECT COUNT(*) FROM admin.document d WHERE d.kb_id = kb.kb_id AND d.enabled = 1)
FROM admin.knowledge_base kb WHERE kb.status = 1 ORDER BY kb.id;
SELECT 'mcp', server_code, name, COALESCE(description, '') FROM admin.mcp_server WHERE status = 1 ORDER BY id;
SELECT 'plugin', p.plugin_id, p.name, COALESCE(p.description, '') FROM admin.plugin p WHERE p.status = 1 ORDER BY p.id;
SELECT 'tool', t.plugin_id, t.tool_id, t.name, COALESCE(t.description, ''), t.config FROM admin.tool t WHERE t.enabled = 1 ORDER BY t.id;
SELECT 'component', code, name, COALESCE(description, '') FROM admin.application_component WHERE status = 1 ORDER BY id;
-- MCP tool names/schemas are fetched live from the MCP server by admin and are not stored in the DB.
