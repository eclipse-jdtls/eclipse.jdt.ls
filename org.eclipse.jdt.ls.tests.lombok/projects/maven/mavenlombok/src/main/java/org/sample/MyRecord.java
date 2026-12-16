package org.sample;

import lombok.NonNull;

public record MyRecord(@NonNull String s, int i) {}