package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

public enum BudgetType {
	@JsonProperty("BundlePricing")
	BUNDLE_PRICING, @JsonProperty("ProductPricing")
	PRODUCT_PRICING, @JsonProperty("SkuPricing")
	SKU_PRICING
}
