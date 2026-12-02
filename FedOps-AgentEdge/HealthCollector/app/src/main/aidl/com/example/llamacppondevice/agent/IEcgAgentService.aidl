package com.example.llamacppondevice.agent;
interface IEcgAgentService {
    String getAgentStatus();
    String predict(in float[] ecgSamples);
}
