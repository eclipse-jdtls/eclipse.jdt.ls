package org.sample;

import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;

@Getter
@Setter
@Accessors(fluent=true)
public class FluentTest {
    private String name;
    private int id;
}
