package com.example.healthcollector;

interface IHealthCollectorDataService {
    String getWeightPredictionInputJson(int sequenceLength);
    String getStepsPredictionInputJson(int windowHours);
    String getHealthCollectorStatusJson();
}
