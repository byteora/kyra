package org.byteora.kyra.orm.mapper;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Build-time index for containers that must not load application classes during augmentation. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.CLASS)
public @interface MapperBinding {
    Class<?> mapper();
    Class<?> implementation();
}
