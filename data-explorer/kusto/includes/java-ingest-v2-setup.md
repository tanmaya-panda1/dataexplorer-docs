---
ms.topic: include
ms.date: 12/04/2026
---

For this example, use JDK 17 or later and set your Maven compiler release to 17. In the `<dependencies>` section of `pom.xml`, use [`kusto-ingest-v2`](https://central.sonatype.com/artifact/com.microsoft.azure.kusto/kusto-ingest-v2) instead of `kusto-ingest`. Use `kusto-data` for queries.

```xml
<dependency>
  <groupId>com.microsoft.azure.kusto</groupId>
  <artifactId>kusto-ingest-v2</artifactId>
  <version>0.0.1-beta</version>
</dependency>
<dependency>
  <groupId>com.microsoft.azure.kusto</groupId>
  <artifactId>kusto-data</artifactId>
  <version>8.0.2</version>
</dependency>
```

Install the [Azure CLI](/cli/azure/install-azure-cli) and sign in with `az login` using an account that can ingest into and query the target table. If your Fabric account has no Azure subscription, use `az login --tenant <tenant-id> --allow-no-subscriptions` instead.

For Fabric, [copy the **Query URI** from your KQL database](/fabric/real-time-intelligence/access-database-copy-uri#copy-uri) and use it as `<your_cluster_uri>`. The V2 client doesn't need a separate ingestion URI.
