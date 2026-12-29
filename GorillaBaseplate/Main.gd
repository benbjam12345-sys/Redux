extends Node3D

# Quest Gorilla-style locomotion prototype based on the supplied Player.cs:
# when a hand is planted against the floor, keep that hand anchored in world
# space and move the player opposite the tracked hand's displacement.

const PLATE_SIZE: float = 80.0
const FLOOR_Y: float = 0.0
const HAND_DOT_RADIUS: float = 0.075
const HAND_CONTACT_HEIGHT: float = 0.19
const MAX_HAND_OFFSET_PER_FRAME: float = 0.50
const MAX_HAND_PUSH_PER_FRAME: float = 0.12
const MAX_HAND_SPEED: float = 6.0
const STICK_DEADZONE: float = 0.18
const STICK_WALK_SPEED: float = 2.8
const STICK_ACCELERATION: float = 10.0
const COAST_DECELERATION: float = 8.0
const CALIBRATED_HEAD_HEIGHT: float = 1.65

@onready var xr_origin: XROrigin3D = $XROrigin3D
@onready var head: XRCamera3D = $XROrigin3D/XRCamera3D
@onready var left_hand: XRController3D = $XROrigin3D/LeftHand
@onready var right_hand: XRController3D = $XROrigin3D/RightHand

var _hand_anchors: Dictionary = {}
var _was_hand_touching: Dictionary = {}
var _horizontal_velocity: Vector3 = Vector3.ZERO
var _left_dot: MeshInstance3D
var _right_dot: MeshInstance3D
var _xr_ready: bool = false
var _floor_calibrated: bool = false


func _ready() -> void:
	_build_world()

	# These names must match the pose actions in openxr_action_map.tres.
	left_hand.pose = &"grip_pose"
	right_hand.pose = &"grip_pose"

	# Put the markers in the world instead of inside the controller nodes.
	# This lets us keep them visible and keep them on top of the floor.
	_left_dot = _make_hand_dot("LeftHandDot")
	_right_dot = _make_hand_dot("RightHandDot")

	var xr_interface: XRInterface = XRServer.find_interface("OpenXR")
	if xr_interface != null:
		if not xr_interface.is_initialized():
			xr_interface.initialize()
		if xr_interface.is_initialized():
			get_viewport().use_xr = true
			DisplayServer.window_set_vsync_mode(DisplayServer.VSYNC_DISABLED)
			_xr_ready = true

	call_deferred("_calibrate_floor_after_tracking")


func _calibrate_floor_after_tracking() -> void:
	# Give Quest tracking time to provide a real head pose before measuring it.
	await get_tree().create_timer(0.75).timeout
	if _xr_ready:
		var tracked_head_y: float = head.global_position.y
		# Stage space should already report the headset above the floor. Some
		# runtimes can start head-local, so give those a floor-height offset.
		if tracked_head_y < 0.65:
			xr_origin.position.y += CALIBRATED_HEAD_HEIGHT - tracked_head_y
	_floor_calibrated = true
	_hand_anchors.clear()
	_was_hand_touching.clear()


func _physics_process(delta: float) -> void:
	_place_hand_dot(_left_dot, left_hand, -1.0)
	_place_hand_dot(_right_dot, right_hand, 1.0)

	if not _xr_ready or not _floor_calibrated:
		return

	var total_push: Vector3 = Vector3.ZERO
	var planted_hands: int = 0

	for hand: XRController3D in [left_hand, right_hand]:
		var key: int = hand.get_instance_id()
		if not hand.get_is_active():
			_hand_anchors.erase(key)
			_was_hand_touching.erase(key)
			continue

		var world_hand_position: Vector3 = hand.global_position
		var touching_floor: bool = world_hand_position.y <= FLOOR_Y + HAND_CONTACT_HEIGHT
		var was_touching: bool = bool(_was_hand_touching.get(key, false))

		if touching_floor:
			if was_touching and _hand_anchors.has(key):
				# This is the same basic push-off rule as GorillaLocomotion:
				# move the origin from the hand's current position back toward
				# the fixed point where the hand first planted.
				var anchor: Vector3 = _hand_anchors[key]
				var hand_offset: Vector3 = anchor - world_hand_position
				hand_offset.y = 0.0
				if hand_offset.length() > MAX_HAND_OFFSET_PER_FRAME:
					hand_offset = hand_offset.normalized() * MAX_HAND_OFFSET_PER_FRAME
				total_push += hand_offset
				planted_hands += 1
			else:
				# First frame of contact: pin the hand at the floor.
				var anchor: Vector3 = world_hand_position
				anchor.y = FLOOR_Y + HAND_DOT_RADIUS
				_hand_anchors[key] = anchor
		else:
			_hand_anchors.erase(key)

		_was_hand_touching[key] = touching_floor

	if planted_hands > 0:
		var push: Vector3 = (total_push / float(planted_hands)).limit_length(MAX_HAND_PUSH_PER_FRAME)
		xr_origin.position.x += push.x
		xr_origin.position.z += push.z
		_horizontal_velocity = (push / maxf(delta, 0.001)).limit_length(MAX_HAND_SPEED)
	else:
		# Optional thumbstick backup so the player can still move while
		# learning/tuning arm pushes. The main movement remains hand-driven.
		var stick: Vector2 = left_hand.get_vector2("primary")
		if stick.length() < STICK_DEADZONE:
			stick = Vector2.ZERO

		if stick != Vector2.ZERO:
			var forward: Vector3 = -head.global_basis.z
			forward.y = 0.0
			forward = forward.normalized()
			var right: Vector3 = head.global_basis.x
			right.y = 0.0
			right = right.normalized()
			var move_direction: Vector3 = right * stick.x + forward * (-stick.y)
			if move_direction.length() > 1.0:
				move_direction = move_direction.normalized()
			var target_velocity: Vector3 = move_direction * STICK_WALK_SPEED
			_horizontal_velocity = _horizontal_velocity.move_toward(target_velocity, STICK_ACCELERATION * delta)
		else:
			_horizontal_velocity = _horizontal_velocity.move_toward(Vector3.ZERO, COAST_DECELERATION * delta)

		xr_origin.position.x += _horizontal_velocity.x * delta
		xr_origin.position.z += _horizontal_velocity.z * delta

	# Keep virtual movement on the plate.
	var half_plate: float = PLATE_SIZE * 0.5 - 2.0
	if absf(xr_origin.position.x) > half_plate or absf(xr_origin.position.z) > half_plate:
		xr_origin.position.x = 0.0
		xr_origin.position.z = 0.0
		_horizontal_velocity = Vector3.ZERO
		_hand_anchors.clear()
		_was_hand_touching.clear()

	# Reposition markers after moving the origin, so they follow the hands.
	_place_hand_dot(_left_dot, left_hand, -1.0)
	_place_hand_dot(_right_dot, right_hand, 1.0)


func _build_world() -> void:
	var world_environment := WorldEnvironment.new()
	var environment := Environment.new()
	environment.background_mode = Environment.BG_COLOR
	environment.background_color = Color(0.105, 0.105, 0.12)
	environment.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	environment.ambient_light_color = Color(1.0, 1.0, 1.0)
	environment.ambient_light_energy = 1.0
	world_environment.environment = environment
	add_child(world_environment)

	var sunlight := DirectionalLight3D.new()
	sunlight.rotation_degrees = Vector3(-48.0, -25.0, 0.0)
	sunlight.light_energy = 1.0
	sunlight.shadow_enabled = false
	add_child(sunlight)

	var plate := StaticBody3D.new()
	plate.name = "BlackBaseplate"
	add_child(plate)

	var floor_mesh := BoxMesh.new()
	floor_mesh.size = Vector3(PLATE_SIZE, 0.20, PLATE_SIZE)

	var floor_material := StandardMaterial3D.new()
	floor_material.albedo_color = Color(0.008, 0.008, 0.01)
	floor_material.roughness = 1.0

	var floor_visual := MeshInstance3D.new()
	floor_visual.name = "BlackFloorVisual"
	floor_visual.mesh = floor_mesh
	floor_visual.material_override = floor_material
	floor_visual.position.y = FLOOR_Y - 0.10
	plate.add_child(floor_visual)

	var floor_shape := BoxShape3D.new()
	floor_shape.size = floor_mesh.size
	var collision := CollisionShape3D.new()
	collision.shape = floor_shape
	collision.position.y = FLOOR_Y - 0.10
	plate.add_child(collision)


func _make_hand_dot(dot_name: String) -> MeshInstance3D:
	var dot_mesh := SphereMesh.new()
	dot_mesh.radius = HAND_DOT_RADIUS
	dot_mesh.height = HAND_DOT_RADIUS * 2.0

	var dot_material := StandardMaterial3D.new()
	dot_material.albedo_color = Color.WHITE
	dot_material.roughness = 0.25
	dot_material.emission_enabled = true
	dot_material.emission = Color.WHITE
	dot_material.emission_energy_multiplier = 1.0

	var dot := MeshInstance3D.new()
	dot.name = dot_name
	dot.mesh = dot_mesh
	dot.material_override = dot_material
	dot.visible = true
	add_child(dot)
	return dot


func _place_hand_dot(dot: MeshInstance3D, hand: XRController3D, side: float) -> void:
	if dot == null:
		return

	var marker_position: Vector3
	if hand.get_is_active():
		marker_position = hand.global_position
	else:
		# Visible fallback markers while OpenXR is waiting for the hand pose.
		# They switch to the real tracked positions as soon as tracking starts.
		var hand_offset := Vector3(side * 0.30, -0.58, -0.55)
		marker_position = head.global_position + head.global_basis * hand_offset

	marker_position.y = maxf(marker_position.y, FLOOR_Y + HAND_DOT_RADIUS)
	dot.global_position = marker_position
	dot.visible = true
