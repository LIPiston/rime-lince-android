        local genuine = candidate:get_genuine().text
        local original_char = (key:repr() == env.first_key)
            and genuine:sub(1, utf8.offset(genuine, 2) - 1)
            or genuine:sub(utf8.offset(genuine, -1))
        -- For a multi-segment direct commit retain only the unambiguous selected
        -- character for lookup; do not reverse-convert the whole display string.
        context:set_property("lince_prediction_direct", original_char)
