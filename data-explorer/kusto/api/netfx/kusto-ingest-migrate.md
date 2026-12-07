---
title: Kusto Ingest - Migrate V1 to V2
description: Guide to migrating Kusto ingestion from Ingest V1 to Ingest V2. Covers client builders, sources, uploaders, ingestion properties, and status tracking with examples.
ms.topic: concept-article
ms.date: 12/07/2026
ms.reviewer: yogilad
zone_pivot_groups: ingest-sdk-language
---

# Migrating from Ingest V1 to Ingest V2

This guide provides code migration steps from Ingest V1 SDK to the Ingest V2 SDK. The guide walks through key differences and improvements and includes detailed code examples and best practice recommendations.

::: zone pivot="csharp"

## Creating the Ingest client

### Ingest V1 - Factory methods

In Ingest V1, clients are created using static factory methods, built from a connection string.

**Example (V1):**

```csharp
var kcsb = new KustoConnectionStringBuilder(clusterUrl).WithAadUserPromptAuthentication();
var client = KustoIngestFactory.CreateQueuedIngestClient(kcsb);
```

### Ingest V2: Builder pattern

In Ingest V2, clients are created using builder classes. This pattern allows for more flexible and readable configuration, supports method chaining, and makes it easier to add new options in the future.

Connection strings are no longer used to create clients. Instead, you provide a `Uri` for the cluster and an authentication provider.

An authentication provider can be any implementation of `Azure.Identity.TokenCredential`, Kusto's `IKustoTokenCredentialsProvider`, or a delegate function of the format `Func<string, Task<KustoTokenCredentials>>`.

**Example - Ingest V2:**

```csharp
using Azure.Identity;
using Kusto.Ingest.V2;

var auth = new InteractiveBrowserCredential();
var client = QueuedIngestClientBuilder.Create(new Uri(clusterUrl))
    .WithAuthentication(auth)
    .Build();
```

**Other V2 clients (similar to V1):**

- `StreamingIngestClientBuilder`
- `ManagedStreamingIngestClientBuilder`

> [!NOTE]
> In both V1 and V2, you can now pass the cluster URL to a client without the "ingest-" prefix. The constructor converts the URL to the correct format automatically.

## Managed Streaming ingestion

Managed Streaming Ingest client is similar to the one in V1 - it tries to stream the data first, and if it fails after a few retries, it falls back to queued ingestion.

In V2, `ManagedStreamingPolicy` becomes the `IManagedStreamingPolicy` interface, which provides methods for finer control of managed streaming.

## Sources

### Ingest V1: Multiple methods for different sources

V1 exposes different methods for each source type, such as `IngestFromStorage`, `IngestFromStreamAsync`, etc. Format and compression are provided in `ingestionProperties`.

**Example (V1):**

```csharp
var ingestionProperties = new KustoIngestionProperties(database, table) { Format = DataSourceFormat.csv };
await client.IngestFromStorageAsync(filePath, ingestionProperties);
await client.IngestFromStreamAsync(stream, ingestionProperties);
```

### Ingest V2: Unified source abstractions

V2 introduces source classes that encapsulate all relevant information, including format and compression. There's one method to ingest a single source: the `IngestAsync` method. The client and source types determine the ingestion behavior.

**Source types:**

- `FileSource` (local files)
- `StreamSource` (.NET streams)
- `BlobSource` (cloud storage)
- `DataReaderSource` (.NET data readers)

The "database" and "table" properties are now parameters of the `IngestAsync` method, rather than properties of the ingestion properties. This means that for most cases, you don't need to create `IngestProperties`.

**Example - Ingest V2:**

```csharp
var source = new FileSource(filePath, DataSourceFormat.csv);
await client.IngestAsync(source, database, table);
```

## Uploaders

> [!IMPORTANT]
>
> * The V1 Ingest SDK operated almost entirely with Azure Storage and Azure Queue and calls to Kusto were fairly limited in quantity.
> 
> * The V2 ingest SDK replaces Azure Queue operations with calls to REST calls Kusto. This means the ingest client is more sensitive to Kusto maintenance windows and request rates. Please be mindful of this an incorporate retries and throttle backoffs in your applications that meet your scale and volume of ingestion needs.

V1 had several limitations:

- It was done implicitly without any control by the SDK user.
- It always used Kusto's internal storage
  - It had hidden costs for the user.
  - Couldn't be monitored or scaled by the user.
  - Private networks caused issues.
- It always used the same strategy to upload the data.

In V2, uploaders are introduced to provide more flexibility and control over the upload process.

- `UserContainersUploader` - Uploads data to a list of user-defined Azure Blob Storage containers.
- `ManagedUploader` - Uploads data to Kusto's internal storage, similar to V1.

You can also implement your own uploader by implementing the `IUploader` interface.

> [!NOTE]
> Uploaders are only relevant for queued ingestion, done from `QueuedIngestClient` or `ManagedStreamingIngestClient`.
> 
> Streaming ingestion sends the data directly in the HTTP request, so it doesn't use uploaders.

By default, the clients create a `ManagedUploader` instance, but you can specify a different uploader using the `WithUploader` method in the builder.

**Example - Ingest V2:**

```csharp
var client = QueuedIngestClientBuilder.Create(new Uri(clusterUrl))
    .WithAuthentication(auth)
    .Build();

// Equivalent to:
var uploader = ManagedUploaderBuilder.Create()
    .WithAuthentication(auth)
    .Build();
var client = QueuedIngestClientBuilder.Create(new Uri(clusterUrl))
    .WithUploader(uploader)
    .Build();

// Or, with user provided upload containers:
var uploader = UserContainersUploaderBuilder.Create()
    .AddContainer("<address>")
    .AddContainer("<address2>", tokenCredential)
    .Build();
```

### Manual uploads

You can use the uploader to convert local and data reader sources to `BlobSource`, and follow by ingesting them with the V2 client.

This allows for greater control of retry and failure behaviors, building ingestion pipelines where upload and ingestion are handled in parallel, and leveraging the Multi-Ingestion API provided by V2 (see advanced topics below).

```csharp
var source = new FileSource(filePath, DataSourceFormat.csv);
BlobSource blobSource = await uploader.UploadAsync(source);
```

Or even multiple sources:

```csharp
BlobSource source1 = new FileSource(filePath1, DataSourceFormat.csv);
BlobSource source2 = new StreamSource(stream, DataSourceFormat.json);
(IEnumerable<BlobSource> successes, IEnumerable<IngestResult> failures) = await uploader.UploadAsync(new[] { source1, source2 });
```

## Ingestion properties

As mentioned before, in V2, these properties are no longer part of the ingestion properties class:

- `database` and `table` are now parameters of the `IngestAsync` method.
- `format` and `compression` are now part of the source classes.

The new class is named `IngestProperties`, and it contains properties that are relevant to the ingestion process, some examples:

- `EnableTracking` - Whether to enable tracking for the ingestion.
- `MappingReference` - The name of the mapping to use for the ingestion.
- `SkipBatching` - Whether to skip batching and ingest the data immediately (equivalent to `FlushImmediately` in V1).
                   Not recommended for most use cases.

**Example (V2):**

```csharp
var source = new FileSource(filePath, DataSourceFormat.csv);
var properties = new IngestProperties
{
    EnableTracking = true,
    MappingReference = "MyMapping"
};
await client.IngestAsync(source, database, table, properties);
```

## Status tracking

In V1, status tracking was done using the `ReportLevel` and `ReportMethod` properties in the ingestion properties.

Tracking was reimplemented in V2 and is now simpler.

### Queued Ingestion

When data is queued for ingestion (via a `QueuedIngestClient` or `ManagedStreamingIngestClient`), the ingestion is asynchronous, and the result isn't immediate.

The method returns an `IngestionOperation` object:

```csharp
var source = new FileSource(filePath, DataSourceFormat.csv);
var operation = await client.IngestAsync(source, database, table);
Assert.IsTrue(operation.IngestionMethod == IngestionMethod.Queued);
```

If `IngestAsync` returns successfully, the data was queued for ingestion, but it can still fail later in the ingestion pipeline.
If you need to track the status of the ingestion, enable tracking by setting `EnableTracking` to true in the `IngestProperties`:

```csharp
var properties = new IngestProperties { EnableTracking = true };
var operation = await client.IngestAsync(source, database, table, properties);
```

Then, `operation` becomes a handle to the ingestion operation, and you can use it to track the status of the ingestion using the client:

```csharp
var summary = await client.GetOperationSummaryAsync(operation);
// `summary.Status` can be `Succeeded`, `Failed`, `InProgress`, or `Cancelled`.
```

You may query the status again until it's no longer `InProgress`.

To get more details about the ingestion, use the `GetIngestionDetailsAsync` method:

```csharp
var details = await client.GetIngestionDetailsAsync(operation);
var blob = details.IngestResults.Single();
blob.Status // Succeeded, Failed, etc.
blob.Details // Additional details about the ingestion
blob.Exception // If the ingestion failed, this will contain the exception details
```

> [!IMPORTANT]
>
> - Each call to `GetOperationSummaryAsync` or `GetIngestionDetailsAsync` will make an HTTP request to the Kusto service.
> - Too frequent calls may lead to throttling or performance issues.
> - Consider waiting a few seconds between calls, or using a backoff strategy.

### Streaming Ingestion

For streaming ingestion, the result of the ingestion is immediate.
If the method returns successfully, the data was ingested successfully.

Still, the interfaces of the methods are the same, and `GetOperationSummaryAsync` and `GetOperationDetailsAsync` return the expected results.

### Managed Streaming Ingestion

Managed streaming ingestion can resolve to either queued or streaming ingestion.
Either way, if tracking is enabled, you may use the same methods to track the status of the ingestion operation.

### Serializing Ingestion Operations

After running an operation with tracking enabled, you may not want to track it immediately.

In V2, you can serialize and deserialize ingestion operations using the `ToJsonString` and `FromJsonString` methods.

This allows you to store the operation in a database or file, and later retrieve it to continue monitoring the ingestion status. You need to use a client that matches the address and type of the client that created the operation, and has tracking enabled.

```csharp
var serialized = operation.ToJsonString();
var deserializedOperation = IngestionOperation.FromJsonString(serialized, client);
var summary = await client.GetOperationSummaryAsync(deserializedOperation);
```

## Advanced topics

### Multi-Ingestion

`QueuedIngestClient` in V2 implements the `IMultiIngest` interface, which allows you to ingest multiple sources in a single call.

The number of sources possible per call is limited. You can get the limit via the method `int GetMaxSourcesPerMultiIngest()` on `IMultiIngest`.

Currently, only a list of `BlobSource` is supported. You might need to use an uploader to convert your local files or streams to `BlobSource` before using this method.

**Example (V2):**

```csharp
var uploader = new ManagedUploaderBuilder()
    .WithAuthentication(auth)
    .Build();
var client = QueuedIngestClientBuilder.Create(new Uri(clusterUrl))
    .WithUploader(uploader)
    .WithAuthentication(auth)
    .Build();
var source1 = new FileSource(filePath1, DataSourceFormat.csv);
var source2 = new FileSource(filePath2, DataSourceFormat.csv);
var (successes, failures) = uploader.UploadManyAsync(new[] { source1, source2 });

foreach (var blob in failures)
{
    Console.WriteLine($"Failed to upload {blob.SourceId}: {blob.Exception?.Message}");
}

var operation = await client.IngestAsync(successes, database, table,
    new IngestProperties { EnableTracking = true });
```

When tracking the operation, the status contains the number of successes and failures:

```csharp
var summary = await client.GetOperationSummaryAsync(operation);
Assert.IsTrue(summary.Successes > 0);
Assert.IsTrue(summary.Failures > 0);
summary.Status // Succeeded, Failed, Cancelled and can also be InProgress in multi-ingestion
```

And you can get the details of each source:

```csharp
var details = await client.GetIngestionDetailsAsync(operation);
foreach (var blob in details.IngestResults)
{
    if (blob.Status == IngestStatus.Succeeded)
    {
        Console.WriteLine($"Blob {blob.BlobName} was ingested successfully.");
    }
    else if (blob.Status == IngestStatus.Failed)
    {
        Console.WriteLine($"Blob {blob.BlobName} failed to ingest: {blob.Exception?.Message}");
    }
}
```

### DataReaderSource

In V2, you can use `DataReaderSource` to ingest data from a .NET `IDataReader` implementation. Unlike other sources, DataReaders can be partially ingested, meaning they can ingest some of the data or be ingested in batches.

When using `IngestAsync` with a `DataReaderSource`, its internal `MaxBytesPerFragment` and `MaxRecordsPerFragment` properties are used to determine how much data to ingest.

Any data beyond that will remain in the reader for the next ingestion call. You can know if the reader has more data to ingest by checking the `HasDataRemaining` property of the `DataReaderSource`.

**Example (V2):**

```csharp
var dataReader = GetMyDataReader();
var source = new DataReaderSource(dataReader, maxBytesPerFragment: 1024);
await client.IngestAsync(source, database, table); // Will ingest up to 1024 bytes of data
if (source.HasDataRemaining)
{
    // There is more data to ingest; you can call IngestAsync again
}
```

If you want to ingest multiple batches of data readers, you can use an uploader:

```csharp
var uploader = new ManagedUploaderBuilder()
    .WithAuthentication(auth)
    .Build();
(IEnumerable<BlobSource> successes, IEnumerable<IngestResult> failures) = await uploader.UploadManyAsync(
    dataReaderSource,
    maxFragmentsToCreate: 10, // defaults to the maximum number of blobs you can ingest in a single operation
    props);

// dataReaderSource.HasDataRemaining can still be true if `maxFragmentsToCreate` was reached before all data was ingested.
if (dataReaderSource.HasDataRemaining)
{
    Console.WriteLine("There is more data to ingest.");
}

await client.IngestAsync(successes, database, table, props);
```

::: zone-end

::: zone pivot="java"

## Before you begin

[!INCLUDE [Java Ingest V2 setup](../../includes/java-ingest-v2-setup.md)]

The V1 examples use the `kusto-ingest` package and these imports:

```java
import com.microsoft.azure.kusto.data.auth.ConnectionStringBuilder;
import com.microsoft.azure.kusto.ingest.IngestClientFactory;
import com.microsoft.azure.kusto.ingest.IngestionMapping;
import com.microsoft.azure.kusto.ingest.IngestionProperties;
import com.microsoft.azure.kusto.ingest.ManagedStreamingIngestClient;
import com.microsoft.azure.kusto.ingest.QueuedIngestClient;
import com.microsoft.azure.kusto.ingest.result.IngestionResult;
import com.microsoft.azure.kusto.ingest.result.IngestionStatus;
import com.microsoft.azure.kusto.ingest.source.BlobSourceInfo;
import com.microsoft.azure.kusto.ingest.source.FileSourceInfo;
import com.microsoft.azure.kusto.ingest.source.StreamSourceInfo;
```

The V2 examples use these imports:

```java
import com.azure.core.credential.TokenCredential;
import com.azure.identity.AzureCliCredentialBuilder;
import com.microsoft.azure.kusto.ingest.v2.IngestClientBase;
import com.microsoft.azure.kusto.ingest.v2.builders.ManagedStreamingIngestClientBuilder;
import com.microsoft.azure.kusto.ingest.v2.builders.QueuedIngestClientBuilder;
import com.microsoft.azure.kusto.ingest.v2.client.IngestionOperation;
import com.microsoft.azure.kusto.ingest.v2.client.ManagedStreamingIngestClient;
import com.microsoft.azure.kusto.ingest.v2.client.QueuedIngestClient;
import com.microsoft.azure.kusto.ingest.v2.client.policy.DefaultManagedStreamingPolicy;
import com.microsoft.azure.kusto.ingest.v2.common.ConfigurationCache;
import com.microsoft.azure.kusto.ingest.v2.common.DefaultConfigurationCache;
import com.microsoft.azure.kusto.ingest.v2.common.models.ClientDetails;
import com.microsoft.azure.kusto.ingest.v2.common.models.ExtendedIngestResponse;
import com.microsoft.azure.kusto.ingest.v2.common.models.IngestKind;
import com.microsoft.azure.kusto.ingest.v2.common.models.IngestRequestPropertiesBuilder;
import com.microsoft.azure.kusto.ingest.v2.common.models.mapping.IngestionMapping;
import com.microsoft.azure.kusto.ingest.v2.models.BlobStatus;
import com.microsoft.azure.kusto.ingest.v2.models.Format;
import com.microsoft.azure.kusto.ingest.v2.models.IngestRequestProperties;
import com.microsoft.azure.kusto.ingest.v2.models.Status;
import com.microsoft.azure.kusto.ingest.v2.models.StatusResponse;
import com.microsoft.azure.kusto.ingest.v2.source.BlobSource;
import com.microsoft.azure.kusto.ingest.v2.source.CompressionType;
import com.microsoft.azure.kusto.ingest.v2.source.FileSource;
import com.microsoft.azure.kusto.ingest.v2.source.StreamSource;
import com.microsoft.azure.kusto.ingest.v2.uploader.ManagedUploader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
```

In the examples, `database` and `table` are the names of your target database and table.

## Creating the Ingest client

### Ingest V1: Factory methods

In Ingest V1, you create clients with static factory methods from a connection string.

**Example (V1):**

```java
ConnectionStringBuilder kcsb = ConnectionStringBuilder.createWithUserPrompt("<your_ingestion_uri>");
QueuedIngestClient client = IngestClientFactory.createClient(kcsb);
```

### Ingest V2: Builder pattern

In Ingest V2, you create clients with builder classes. Connection strings are no longer used. Instead, you pass the cluster URI and an Azure Identity `TokenCredential`, such as `AzureCliCredential` or `DefaultAzureCredential`.

**Example (V2):**

```java
TokenCredential credential = new AzureCliCredentialBuilder().build();
QueuedIngestClient client = QueuedIngestClientBuilder.create("<your_cluster_uri>")
        .withAuthentication(credential)
        .build();
```

**Other V2 clients:**

- `StreamingIngestClientBuilder`
- `ManagedStreamingIngestClientBuilder`

> [!NOTE]
> You can pass the query URI to a V2 builder. The builder converts it to the ingestion URI by adding the `ingest-` prefix. For Fabric, use the KQL database's **Query URI**.

V2 clients implement `Closeable`. Close them when you're done, or create them in a `try`-with-resources statement.

## Managed Streaming ingestion

Like in V1, the V2 managed streaming client tries to stream the data first. Depending on the error and the policy, it retries or falls back to queued ingestion.

**Example (V1):**

```java
ManagedStreamingIngestClient client = IngestClientFactory.createManagedStreamingIngestClient(kcsb);
```

**Example (V2):**

```java
ManagedStreamingIngestClient client = ManagedStreamingIngestClientBuilder.create("<your_cluster_uri>")
        .withAuthentication(credential)
        .withManagedStreamingIngestPolicy(new DefaultManagedStreamingPolicy())
        .build();
```

In V2, `ManagedStreamingPolicy` is an interface. If you don't set a policy, the client uses `DefaultManagedStreamingPolicy`. Implement the interface for finer control of when the client streams, retries, or falls back to queued ingestion.

By default, if streaming ingestion is disabled for the table or database, the request fails instead of falling back to queued ingestion. To fall back in that case, use a policy whose `getContinueWhenStreamingIngestionUnavailable()` returns `true`.

> [!IMPORTANT]
> In Java preview `0.0.1-beta`, if a streaming attempt has already read a `FileSource`, the client can't rewind that file for a retry or for fallback to queued ingestion. If you need reliable retries for a file, use a `QueuedIngestClient`.

## Sources

### Ingest V1: Multiple methods for different sources

V1 has a different method and source class for each source type, such as `ingestFromFile` with `FileSourceInfo`. The format is set in `IngestionProperties`.

**Example (V1):**

```java
IngestionProperties props = new IngestionProperties(database, table);
props.setDataFormat(IngestionProperties.DataFormat.CSV);
client.ingestFromFile(new FileSourceInfo("stormevents.csv"), props);
client.ingestFromStream(new StreamSourceInfo(inputStream), props);
client.ingestFromBlob(new BlobSourceInfo("<your_blob_uri>"), props);
```

### Ingest V2: Unified source abstractions

V2 has source classes that hold the format and compression of the data. One method, `ingestAsyncJava`, ingests any source. The client type decides whether the data is queued or streamed.

**Source types:**

- `FileSource` (local files)
- `StreamSource` (Java `InputStream`)
- `BlobSource` (cloud storage)

The database and table are now parameters of `ingestAsyncJava`. For most cases, you don't need ingestion properties, so you can pass `null`.

`ingestAsyncJava` returns a `CompletableFuture`. Call `get()` to wait for the request to finish, or combine the futures if your app is asynchronous.

**Example (V2):**

```java
FileSource file = new FileSource(Path.of("stormevents.csv"), Format.csv);
StreamSource stream = new StreamSource(inputStream, Format.csv);
BlobSource blob = new BlobSource("<your_blob_uri>", Format.csv, UUID.randomUUID(), CompressionType.NONE);
client.ingestAsyncJava(database, table, file, null).get();
```

V2 has no source for a JDBC `ResultSet`, which V1 supports with `ResultSetSourceInfo`. Write the rows to a stream, for example as CSV, and ingest it with a `StreamSource`.

## Uploaders

> [!IMPORTANT]
>
> * The V1 Ingest SDK works mostly with Azure Storage and Azure Queue, and makes few calls to Kusto.
>
> * The V2 Ingest SDK replaces Azure Queue operations with REST calls to Kusto. This makes the ingest client more sensitive to Kusto maintenance windows and request rates. Add retries and throttling backoff that suit your ingestion scale and volume.

In V1, uploads to storage happen automatically, always to Kusto's internal storage. In V2, an uploader handles this step, and you can replace it.

- `ManagedUploader` uploads data to Kusto's internal storage, like V1. The clients create one by default.
- To upload to your own storage, implement the `ICustomUploader` interface, and wrap it with `CustomUploaderHelper.asUploader`. Unlike .NET, Java doesn't include a ready-made uploader for user containers.

> [!NOTE]
> Uploaders are only used for queued ingestion, by `QueuedIngestClient` or `ManagedStreamingIngestClient`.
>
> Streaming ingestion doesn't use uploaders. For a `FileSource` or `StreamSource`, it sends the data directly in the HTTP request. For a `BlobSource`, it sends the blob URI, and the service reads the blob, so the service must be able to access it.

To create your own `ManagedUploader` and pass it to a client, use `withUploader`. The second argument tells the client whether to close the uploader when the client closes.

**Example (V2):**

```java
ConfigurationCache config = DefaultConfigurationCache.create(
        IngestClientBase.getIngestionEndpoint("<your_cluster_uri>"),
        credential,
        new ClientDetails("MyApp", null, "1.0"));
ManagedUploader uploader = ManagedUploader.builder()
        .withConfigurationCache(config)
        .withTokenCredential(credential)
        .build();
QueuedIngestClient client = QueuedIngestClientBuilder.create("<your_cluster_uri>")
        .withAuthentication(credential)
        .withUploader(uploader, true)
        .build();
```

### Manual uploads

You can use the uploader to turn a local file or stream into a `BlobSource`, and then ingest it with a V2 client. This gives you more control over retries and failures. It also lets you upload and ingest in parallel, or ingest many blobs in one call, as described in **Multi-Ingestion** later in this article.

The uploader compresses text formats, such as CSV, with gzip before uploading. The returned `BlobSource` records the compression.

**Example (V2):**

```java
BlobSource uploaded = uploader.uploadAsyncJava(new FileSource(Path.of("stormevents.csv"), Format.csv)).get();
client.ingestAsyncJava(database, table, uploaded, null).get();
```

## Ingestion properties

In V2, ingestion properties no longer include:

- The database and table, which are now parameters of `ingestAsyncJava`.
- The format and compression, which are now part of the source classes.

You build V2 properties with `IngestRequestPropertiesBuilder`.

| V1 (`IngestionProperties`) | V2 |
|---|---|
| `setDataFormat(...)` | The source's `Format` |
| `setIngestionMapping(name, kind)` | `withIngestionMapping(new IngestionMapping(name, type))` |
| `setIgnoreFirstRecord(true)` | `withIgnoreFirstRecord(true)` |
| `setFlushImmediately(true)` | `withSkipBatching(true)`. Not recommended for most use cases. |
| `setReportLevel(...)` and `setReportMethod(...)` | `withEnableTracking(true)` |

**Example (V2):**

```java
FileSource file = new FileSource(Path.of("stormevents.csv"), Format.csv);
IngestRequestProperties props = IngestRequestPropertiesBuilder.create()
        .withEnableTracking(true)
        .withIngestionMapping(new IngestionMapping("MyMapping", IngestionMapping.IngestionMappingType.CSV))
        .build();
client.ingestAsyncJava(database, table, file, props).get();
```

## Status tracking

In V1, status tracking used the report level and report method in the ingestion properties.

**Example (V1):**

```java
props.setReportLevel(IngestionProperties.IngestionReportLevel.FAILURES_AND_SUCCESSES);
props.setReportMethod(IngestionProperties.IngestionReportMethod.TABLE);
IngestionResult result = client.ingestFromFile(new FileSourceInfo("stormevents.csv"), props);
IngestionStatus status = result.getIngestionStatusCollection().get(0);
```

V2 reimplements tracking and makes it simpler.

### Queued Ingestion

When data is queued for ingestion, by a `QueuedIngestClient` or a `ManagedStreamingIngestClient`, the ingestion is asynchronous, and the result isn't immediate.

If `ingestAsyncJava(...).get()` returns successfully, the data was queued for ingestion, but it can still fail later in the ingestion pipeline. To track the ingestion, set `withEnableTracking(true)`, and create an `IngestionOperation` from the response:

```java
FileSource file = new FileSource(Path.of("stormevents.csv"), Format.csv);
IngestRequestProperties props = IngestRequestPropertiesBuilder.create().withEnableTracking(true).build();
ExtendedIngestResponse response = client.ingestAsyncJava(database, table, file, props).get();
IngestionOperation operation = new IngestionOperation(
        response.getIngestResponse().getIngestionOperationId(),
        database, table, response.getIngestionType());
```

Then use the client to get a summary of the ingestion status:

```java
Status summary = client.getOperationSummaryAsyncJava(operation).get();
System.out.println("Succeeded: " + summary.getSucceeded() + ", failed: " + summary.getFailed()
        + ", in progress: " + summary.getInProgress() + ", canceled: " + summary.getCanceled());
```

To get details about each source, use `getOperationDetailsAsyncJava`:

```java
StatusResponse details = client.getOperationDetailsAsyncJava(operation).get();
for (BlobStatus blob : details.getDetails()) {
    System.out.println(blob.getSourceId() + ": " + blob.getStatus() + " " + blob.getDetails());
}
```

A `QueuedIngestClient` can also wait until the operation finishes. `pollForCompletion` checks the status at the interval you set. It fails if any source fails to ingest, or if the operation doesn't finish in time. A timeout doesn't mean the ingestion failed. Check the same operation again instead of resubmitting the data.

A normal return means every source finished, not that every source succeeded. A canceled source doesn't cause an error, so check the canceled count before you treat the operation as successful.

```java
StatusResponse finalStatus = client.pollForCompletion(
        operation, Duration.ofSeconds(30), Duration.ofMinutes(10)).get();
Long canceled = finalStatus.getStatus().getCanceled();
if (canceled != null && canceled > 0) {
    System.out.println(canceled + " source(s) were canceled and not ingested.");
}
```

> [!IMPORTANT]
>
> - Each status call makes an HTTP request to the Kusto service.
> - Calling too often may lead to throttling or performance issues.
> - Wait a few seconds between calls, or use a backoff strategy.

### Streaming Ingestion

For streaming ingestion, the result is immediate. If `ingestAsyncJava(...).get()` returns successfully, the data was ingested.

Unlike .NET, Java doesn't track streaming operations. The status methods return an empty result for them.

### Managed Streaming Ingestion

Managed streaming ingestion can resolve to either streaming or queued ingestion. Check `response.getIngestionType()`:

- `IngestKind.STREAMING`: The data was ingested.
- `IngestKind.QUEUED`: The data was queued. If tracking is enabled, track it with `getOperationSummaryAsyncJava` and `getOperationDetailsAsyncJava`, as with queued ingestion.

### Saving ingestion operations

After running an operation with tracking enabled, you may not want to track it right away.

The Java SDK doesn't have JSON helpers for ingestion operations, unlike .NET. Instead, save the operation ID, database, table, and ingestion type, for example in a database or file. Later, create the `IngestionOperation` again, and check its status with a client of the same type and address as the client that created the operation.

```java
String savedId = operation.getOperationId();
// Later:
IngestionOperation restored = new IngestionOperation(savedId, database, table, IngestKind.QUEUED);
Status restoredSummary = client.getOperationSummaryAsyncJava(restored).get();
```

## Advanced topics

### Multi-Ingestion

A V2 `QueuedIngestClient` can ingest multiple sources in a single call.

Only a list of `BlobSource` is supported, and all blobs must have the same format. You might need to use an uploader to turn your local files or streams into `BlobSource` objects first.

The number of sources per call is limited. Get the limit with `getMaxSourcesPerMultiIngestJava()`.

**Example (V2):**

```java
List<BlobSource> blobs = new ArrayList<>();
for (String path : List.of("stormevents-1.csv", "stormevents-2.csv")) {
    blobs.add(uploader.uploadAsyncJava(new FileSource(Path.of(path), Format.csv)).get());
}
int maxSources = client.getMaxSourcesPerMultiIngestJava().get();
IngestRequestProperties props = IngestRequestPropertiesBuilder.create().withEnableTracking(true).build();
ExtendedIngestResponse response = client.ingestAsyncJava(database, table, blobs, props).get();
```

When you track the operation, the summary counts the sources that succeeded and failed, and `getOperationDetailsAsyncJava` returns the status of each source.

### DataReaderSource

`DataReaderSource` is available only in .NET. Java has no equivalent.

::: zone-end

## Related content

* [Create an app to get data using queued ingestion](../get-started/app-queued-ingestion.md)
* [Stream data for ingestion](../get-started/app-managed-streaming-ingest.md)
