package com.fedops.contract;

interface ILocalDatasetProvider {

    String getCapabilitiesJson();

    String prepareDataset(String requestJson);
}