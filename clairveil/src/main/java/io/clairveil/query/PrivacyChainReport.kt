package io.clairveil.query

import io.clairveil.core.merkle.TreeState

public data class PrivacyChainReport(
    public val chainId: String,
    public val treeState: TreeState?,
    public val auditConfigJson: String?,
    public val disclosureConfigJson: String?,
    public val circuitConfigJson: String?,
    public val nodeInfoJson: String?
) {
    public val observedChainId: String?
        get() = nodeInfoJson?.let { runCatching { org.json.JSONObject(it).optJSONObject("default_node_info")?.optString("network") }.getOrNull() }
            ?.takeIf(String::isNotBlank)

    public val hasPrivacyRestQueries: Boolean
        get() = treeState != null ||
            auditConfigJson != null ||
            disclosureConfigJson != null ||
            circuitConfigJson != null

    public val hasClairveilPrivacyModule: Boolean
        get() = nodeInfoJson?.contains("github.com/DELIGHT-LABS/clairveil") == true

    public val hasPrivacyDeploymentSignal: Boolean
        get() = hasClairveilPrivacyModule || hasPrivacyRestQueries
}
