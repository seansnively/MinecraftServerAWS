package com.minecraftaws.common.aws;

import java.util.Optional;
import software.amazon.awssdk.services.ssm.SsmClient;
import software.amazon.awssdk.services.ssm.model.GetParameterRequest;
import software.amazon.awssdk.services.ssm.model.ParameterNotFoundException;
import software.amazon.awssdk.services.ssm.model.ParameterType;
import software.amazon.awssdk.services.ssm.model.PutParameterRequest;

/** {@link Parameters} backed by SSM Parameter Store (String parameters under a prefix such as /minecraft/friends). */
public final class SsmParameters implements Parameters {

    private final SsmClient ssm;
    private final String prefix;

    public SsmParameters(SsmClient ssm, String prefix) {
        this.ssm = ssm;
        this.prefix = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
    }

    @Override
    public Optional<String> find(String name) {
        try {
            return Optional.of(ssm.getParameter(GetParameterRequest.builder().name(prefix + "/" + name).build())
                    .parameter().value());
        } catch (ParameterNotFoundException e) {
            return Optional.empty();
        }
    }

    @Override
    public void put(String name, String value) {
        ssm.putParameter(PutParameterRequest.builder().name(prefix + "/" + name).value(value)
                .type(ParameterType.STRING).overwrite(true).build());
    }
}
