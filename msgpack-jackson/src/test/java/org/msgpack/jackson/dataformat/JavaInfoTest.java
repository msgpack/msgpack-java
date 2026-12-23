//
// MessagePack for Java
//
//    Licensed under the Apache License, Version 2.0 (the "License");
//    you may not use this file except in compliance with the License.
//    You may obtain a copy of the License at
//
//        http://www.apache.org/licenses/LICENSE-2.0
//
//    Unless required by applicable law or agreed to in writing, software
//    distributed under the License is distributed on an "AS IS" BASIS,
//    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
//    See the License for the specific language governing permissions and
//    limitations under the License.
//
package org.msgpack.jackson.dataformat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

public class JavaInfoTest
{
    @Test
    public void testAndroidSkipsStringValueFieldLookup()
    {
        // Android (Dalvik/ART) has no String.value field; the lookup must
        // be skipped so ART does not log the missing field to logcat.
        assertFalse(JavaInfo.isStringValueFieldChars("Dalvik"));
    }

    @Test
    public void testOtherVmsInspectStringValueField()
            throws NoSuchFieldException
    {
        boolean expected = String.class.getDeclaredField("value").getType() == char[].class;
        assertEquals(expected, JavaInfo.isStringValueFieldChars("OpenJDK 64-Bit Server VM"));
        assertEquals(expected, JavaInfo.isStringValueFieldChars(null));
        assertEquals(JavaInfo.isStringValueFieldChars(System.getProperty("java.vm.name")),
                JavaInfo.STRING_VALUE_FIELD_IS_CHARS.get());
    }
}
