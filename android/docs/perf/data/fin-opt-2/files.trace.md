trace window: 5383 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      93.1     1.15     2.36
AndroidOwner:measureAndLayout                           168      49.2     0.29     0.58
animation                                                74      43.1     0.58     1.46
compose:lazy:prefetch:execute:urgent                     38      38.4     1.01     1.19
compose:lazy:prefetch:compose                            55      25.6     0.46     0.66
traversal                                                80      25.4     0.32     0.81
draw-VRI[MainActivity]                                   80      24.8     0.31     0.80
input                                                    81      24.0     0.30     0.44
VRI[MainActivity]                                        81      23.9     0.29     0.44
Record View#draw()                                       80      20.2     0.25     0.74
Compose:recompose                                        96      19.4     0.20     0.45
AndroidOwner:onTouch                                     96      18.7     0.19     0.56
compose:lazy:prefetch:measure                            55      18.2     0.33     0.48
AndroidOwner:draw                                        79      17.2     0.22     0.69
TextStringSimpleNode::measure                           108      16.0     0.15     0.32
compose:lazy:prefetch:apply                              55       9.8     0.18     0.23
PausedComposition:applyChanges                           55       9.3     0.17     0.22
AndroidOwner:outOfFrameExecutor                          54       5.9     0.11     0.22
Compose:deactivate                                       56       5.3     0.09     0.20
TextLayout:initLayout                                   108       4.7     0.04     0.09
postAndWait                                              80       4.0     0.05     0.08
Constructing StaticLayout                               108       3.5     0.03     0.06
Compose:onForgotten                                      56       2.8     0.05     0.16
Compose:recordChanges                                    55       2.5     0.05     0.08
Recomposer:recompose                                      3       1.4     0.48     0.60
Compose:onPositionedCallbacks                            83       1.1     0.01     0.03
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xd5d68      1       0.7     0.71     0.71
ViewPostImeInputStage id=0xd5d68ba0                       1       0.7     0.66     0.66
Compose:onRemembered                                     55       0.5     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xc6f4b      1       0.5     0.47     0.47
deliverInputEvent src=0x# eventTimeNano=# id=0xe84fa      1       0.5     0.46     0.46
ViewPostImeInputStage id=0xc6f4b2db                       1       0.4     0.45     0.45
deliverInputEvent src=0x# eventTimeNano=# id=0xd#ff9      1       0.4     0.45     0.45
deliverInputEvent src=0x# eventTimeNano=# id=0xcba#f      1       0.4     0.44     0.44
deliverInputEvent src=0x# eventTimeNano=# id=0xd50b4      1       0.4     0.44     0.44
ViewPostImeInputStage id=0xe84fa9ab                       1       0.4     0.43     0.43
compose:lazy:prefetch:resolve-nested                     55       0.4     0.01     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xdd17e      1       0.4     0.43     0.43
ViewPostImeInputStage id=0xd#ff90                         1       0.4     0.42     0.42

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     551.9     6.90     8.20
Drawing  0.00  0.00 #.00 #.00                            81     551.6     6.81     7.98
eglSwapBuffersWithDamageKHR                              81     515.2     6.36     7.33
egl::Surface::swapWithDamage                             81     514.6     6.35     7.33
WindowSurfaceVk::swapImpl                                81     514.3     6.35     7.32
WindowSurfaceVk::present                                 81     514.2     6.35     7.32
QueuePresentKHR                                          81     509.0     6.28     7.27
flush commands                                           81      20.5     0.25     0.35
~GraphicBuffer                                           81      14.5     0.18     0.29
freeBuffer                                               81      14.4     0.18     0.29
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.2     0.07     0.13
queueBuffer                                             162       9.1     0.06     0.17
dispatchFrameCallbacks                                   60       6.7     0.11     6.67
prepareAndDraw                                            1       6.7     6.66     6.66
ContextVk::flushAndSubmitCommands                       162       5.5     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.3     0.03     0.08
Renderer::flushRenderPassCommands                       162       3.7     0.02     0.07
FillRectOp                                              702       3.5     0.01     0.05
RenderPassCommandBufferHelper::flushToPrimary           162       3.5     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.07
AtlasTextOp                                             544       3.1     0.01     0.06
SecondaryCommandBuffer::executeCommands                 244       3.1     0.01     0.07
PathStencilCoverOp                                      162       2.5     0.02     0.05
syncFrameState                                           80       2.4     0.03     0.06
prepareTree                                              81       2.2     0.03     0.05
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     45       1.6     0.04     0.05
Renderer::flushOutsideRPCommands                         82       1.5     0.02     0.04
CircularRRectOp                                         624       1.5     0.00     0.02
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.01
importBuffer                                             81       1.3     0.02     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
DrawAtlasPathOp                                         538       1.0     0.00     0.01
query                                                  1863       1.0     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.10
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
FillRRectOp                                             162       0.6     0.00     0.01
