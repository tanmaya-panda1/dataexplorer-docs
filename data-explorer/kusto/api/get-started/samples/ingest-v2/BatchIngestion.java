package com.mycompany.app;

import com.azure.identity.AzureCliCredentialBuilder;
import com.microsoft.azure.kusto.data.Client;
import com.microsoft.azure.kusto.data.ClientFactory;
import com.microsoft.azure.kusto.data.auth.ConnectionStringBuilder;
// <IngestImports>
import com.microsoft.azure.kusto.ingest.v2.builders.QueuedIngestClientBuilder;
import com.microsoft.azure.kusto.ingest.v2.common.models.IngestRequestPropertiesBuilder;
import com.microsoft.azure.kusto.ingest.v2.models.Format;
import com.microsoft.azure.kusto.ingest.v2.source.FileSource;
import java.nio.file.Path;
// </IngestImports>

public class BatchIngestion {
    public static void main(String[] args) throws Exception {
        // <Connect>
        String clusterUri = "<your_cluster_uri>";
        String database = "<your_database>";
        String table = "MyStormEvents";
        var credential = new AzureCliCredentialBuilder().build();
        Client kustoClient = ClientFactory.createClient(
                ConnectionStringBuilder.createWithTokenCredential(clusterUri, credential));
        System.out.println("Number of rows before ingestion:");
        printQuery(kustoClient, database, table + " | count");
        // </Connect>

        // <QueueFile>
        try (var ingestClient = QueuedIngestClientBuilder.create(clusterUri)
                .withAuthentication(credential).build()) {
            var file = new FileSource(Path.of("stormevents.csv"), Format.csv);
            var props = IngestRequestPropertiesBuilder.create().withIgnoreFirstRecord(true).build();
            ingestClient.ingestAsyncJava(database, table, file, props).get();
        }
        // </QueueFile>

        // <QueryAfter>
        Thread.sleep(30_000);
        System.out.println("Number of rows after ingestion:");
        printQuery(kustoClient, database, table + " | count");
        System.out.println("Last ingested row:");
        printQuery(kustoClient, database, table + " | top 1 by ingestion_time()");
        // </QueryAfter>
    }

    // <PrintQuery>
    static void printQuery(Client client, String database, String query) throws Exception {
        var results = client.executeQuery(database, query).getPrimaryResults();
        while (results.next()) {
            var columns = results.getColumns();
            for (int i = 0; i < columns.length; i++) {
                System.out.println(columns[i].getColumnName() + " - " + results.getObject(i));
            }
        }
    }
    // </PrintQuery>
}
